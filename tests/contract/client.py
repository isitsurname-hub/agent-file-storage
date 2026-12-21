"""Black-box HTTPS checks. Use only via run.sh with its disposable database."""
from concurrent.futures import ThreadPoolExecutor
from http.client import HTTPSConnection
from pathlib import Path
from urllib.parse import urlencode
import copy
import json
import os
import secrets
import ssl
import subprocess
import time
import uuid

import jsonschema
import yaml

project = os.environ["COMPOSE_PROJECT_NAME"]
assert project.startswith("afsa") and len(project) == 28 and __debug__
dc = ["docker", "compose", "--env-file", "/dev/null", "-p", project, "-f", "compose.yaml"]
tls = ssl.create_default_context(cafile="secrets/tls/local.cer")
spec = yaml.safe_load(Path("api/openapi.yaml").read_text())
operations = {op["operationId"]: (verb.upper(), path, op)
              for path, methods in spec["paths"].items() for verb, op in methods.items()}
seen = set()
canaries = [os.environ[key] for key in ["TLS_PASSWORD", "DB_PASSWORD", "MIGRATOR_PASSWORD", "POSTGRES_PASSWORD"]]


def sql(statement):
    return subprocess.check_output(dc + ["exec", "-T", "db", "psql", "-XqAt", "-v", "ON_ERROR_STOP=1",
                                         "-U", "postgres", "-d", "environment_test"],
                                   text=True, input=statement).strip()


def resolve(value):
    if isinstance(value, dict):
        if "$ref" in value:
            node = spec
            for key in value["$ref"].split("/")[1:]:
                node = node[key]
            return resolve(node)
        return {k: resolve(v) for k, v in value.items()}
    if isinstance(value, list):
        return [resolve(v) for v in value]
    return value


def validate(value, schema):
    validator = jsonschema.Draft202012Validator(resolve(schema), format_checker=jsonschema.FormatChecker())
    error = next(validator.iter_errors(value), None)
    if error:
        raise AssertionError((list(error.path), error.validator))


for schema in spec["components"]["schemas"].values():
    jsonschema.Draft202012Validator.check_schema(resolve(schema))
    if "example" in schema:
        validate(schema["example"], schema)


class Client:
    cookie = token = bearer = None

    def call(self, operation, status=200, data=None, target=None, query=None, headers=None):
        verb, path, op = operations[operation]
        if target:
            path = path.replace("{id}", target)
        if query:
            path += "?" + urlencode(query)
        h = {"Origin": "https://localhost:8443", "Content-Type": "application/json"}
        if self.bearer:
            h["Authorization"] = "Bearer " + self.bearer
        if self.cookie:
            h["Cookie"] = self.cookie
        if self.token and verb != "GET":
            h["X-CSRF-TOKEN"] = self.token
        h.update(headers or {})
        if isinstance(data, bytes):
            h["Content-Type"] = "application/octet-stream"
        elif data and (status == 200 or status == 201):
            validate(data, op["requestBody"]["content"]["application/json"]["schema"])
        with_connection = HTTPSConnection("localhost", 8443, context=tls, timeout=12)
        try:
            with_connection.request(verb, path, data if isinstance(data, bytes) else json.dumps(data) if data is not None else None, h)
            response = with_connection.getresponse()
            body = response.read()
        finally:
            with_connection.close()
        if response.status not in (status if isinstance(status, tuple) else (status,)):
            raise AssertionError((operation, response.status, status, len(body)))
        assert "no-store" in response.getheader("Cache-Control", "")
        result = None
        if operation.startswith("agent"):
            assert not response.getheader("Set-Cookie")
        if response.status == 200 and operation in ("download", "agentDownload"):
            assert response.getheader("Content-Type") == "application/octet-stream"
            assert response.getheader("Content-Disposition").startswith("attachment")
            assert response.getheader("X-Content-Type-Options") == "nosniff"
            assert int(response.getheader("Content-Length")) == len(body)
            result = body, response.getheader("ETag")
        elif response.status != 204:
            assert response.getheader("Content-Type").startswith("application/json")
            result = json.loads(body)
            schema = resolve(op["responses"][str(response.status)])["content"]["application/json"]["schema"]
            validate(result, schema)
        else:
            assert not body
        cookie = response.getheader("Set-Cookie")
        if cookie:
            for attribute in ["Secure", "HttpOnly", "SameSite=Lax", "Path=/"]:
                assert attribute in cookie, attribute
            assert "Domain=" not in cookie
            self.cookie = cookie.split(";")[0]
            canaries.append(self.cookie)
        if operation == "csrf" and response.status == 200:
            self.token = result["token"]
            canaries.append(self.token)
        if operation == "logout" and response.status == 204:
            assert "Max-Age=0" in cookie
            self.token = self.cookie = None
        seen.add((operation, response.status < 300))
        return response.status if isinstance(status, tuple) else result


def credentials(login, length):
    password = secrets.token_urlsafe(16)[:14] + "🔏" * (length - 14)
    canaries.append(password[:14])
    return {"login": login, "password": password}
