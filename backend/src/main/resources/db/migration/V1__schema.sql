CREATE TABLE store_info (
  singleton boolean PRIMARY KEY DEFAULT true CHECK (singleton),
  volume_id uuid NOT NULL DEFAULT gen_random_uuid() UNIQUE
);

CREATE TABLE app_user (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  login text COLLATE "C" NOT NULL UNIQUE CHECK (login ~ '^[a-z0-9_]{3,48}$'),
  password_hash text NOT NULL CHECK (password_hash <> ''),
  created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);

CREATE TABLE workspace (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  owner_id uuid NOT NULL UNIQUE REFERENCES app_user(id) ON UPDATE RESTRICT ON DELETE RESTRICT,
  root_id uuid GENERATED ALWAYS AS (id) STORED,
  generation bigint NOT NULL DEFAULT 0 CHECK (generation >= 0),
  used_bytes bigint NOT NULL DEFAULT 0,
  quota_bytes bigint NOT NULL CHECK (quota_bytes > 0),
  CHECK (used_bytes BETWEEN 0 AND quota_bytes)
);

CREATE TABLE content_object (
  id uuid PRIMARY KEY,
  space_id uuid NOT NULL REFERENCES workspace(id) ON UPDATE RESTRICT ON DELETE RESTRICT,
  byte_count bigint NOT NULL CHECK (byte_count >= 0),
  sha256 bytea NOT NULL CHECK (octet_length(sha256) = 32),
  created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
  retired_at timestamptz,
  UNIQUE (space_id, id)
);
CREATE INDEX content_gc ON content_object(retired_at,id) WHERE retired_at IS NOT NULL;

CREATE TABLE node (
  space_id uuid NOT NULL REFERENCES workspace(id) ON UPDATE RESTRICT ON DELETE RESTRICT,
  id uuid NOT NULL DEFAULT gen_random_uuid(),
  parent_id uuid,
  parent_kind text GENERATED ALWAYS AS ('D'::text) STORED,
  kind text NOT NULL CHECK (kind IN ('D','F')),
  name text COLLATE "C" NOT NULL,
  content_id uuid UNIQUE,
  revision bigint,
  modified_at timestamptz NOT NULL DEFAULT clock_timestamp(),
  PRIMARY KEY (space_id,id),
  UNIQUE (space_id,id,kind),
  UNIQUE NULLS NOT DISTINCT (space_id,parent_id,name),
  FOREIGN KEY (space_id,parent_id,parent_kind) REFERENCES node(space_id,id,kind)
    ON UPDATE RESTRICT ON DELETE RESTRICT,
  FOREIGN KEY (space_id,content_id) REFERENCES content_object(space_id,id)
    ON UPDATE RESTRICT ON DELETE RESTRICT,
  CHECK (parent_id IS DISTINCT FROM id),
  CHECK ((id = space_id AND parent_id IS NULL AND kind = 'D' AND name = '')
      OR (id <> space_id AND parent_id IS NOT NULL AND char_length(name) BETWEEN 1 AND 120
          AND name IS NFC NORMALIZED AND btrim(name) <> '' AND name NOT IN ('.','..')
          AND strpos(name,'/') = 0 AND strpos(name,chr(92)) = 0
          AND name !~ '[[:cntrl:]]')),
  CHECK ((kind = 'D' AND content_id IS NULL AND revision IS NULL)
      OR (kind = 'F' AND content_id IS NOT NULL AND revision IS NOT NULL AND revision > 0))
);
ALTER TABLE workspace ADD CONSTRAINT workspace_root
  FOREIGN KEY (id,root_id) REFERENCES node(space_id,id)
  ON UPDATE NO ACTION ON DELETE NO ACTION DEFERRABLE INITIALLY DEFERRED;

CREATE TABLE api_token (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  space_id uuid NOT NULL REFERENCES workspace(id) ON UPDATE RESTRICT ON DELETE RESTRICT,
  root_id uuid,
  root_kind text GENERATED ALWAYS AS ('D'::text) STORED,
  label text NOT NULL CHECK (char_length(btrim(label)) BETWEEN 1 AND 64),
  mode text NOT NULL CHECK (mode IN ('READ','READ_WRITE')),
  verifier bytea NOT NULL CHECK (octet_length(verifier) = 32),
  issued_at timestamptz NOT NULL DEFAULT clock_timestamp(),
  expires_at timestamptz NOT NULL,
  closed_at timestamptz,
  close_reason text CHECK (close_reason IN ('REVOKED','EXPIRED','ROOT_GONE','RESTORE')),
  FOREIGN KEY (space_id,root_id,root_kind) REFERENCES node(space_id,id,kind)
    ON UPDATE RESTRICT ON DELETE RESTRICT,
  CHECK (root_id IS NULL OR root_id <> space_id),
  CHECK (isfinite(issued_at) AND isfinite(expires_at) AND expires_at > issued_at),
  CHECK ((closed_at IS NULL) = (close_reason IS NULL)),
  CHECK (root_id IS NOT NULL OR closed_at IS NOT NULL)
);
CREATE INDEX token_folder ON api_token(space_id,root_id);
CREATE INDEX token_expiry ON api_token(space_id,expires_at) WHERE closed_at IS NULL;

CREATE TABLE audit_event (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  space_id uuid NOT NULL REFERENCES workspace(id) ON UPDATE RESTRICT ON DELETE RESTRICT,
  op_id uuid NOT NULL,
  occurred_at timestamptz NOT NULL DEFAULT clock_timestamp(),
  actor text NOT NULL CHECK (actor IN ('OWNER','TOKEN','SYSTEM')),
  token_id uuid,
  action text NOT NULL CHECK (action IN
    ('REGISTER','MKDIR','CREATE','REPLACE','DELETE','MOVE','RENAME','ISSUE',
     'REVOKE','EXPIRE','ROOT_GONE','RESTORE','LIST','STAT','DOWNLOAD','HISTORY','TOKENS')),
  object_id uuid,
  outcome text NOT NULL CHECK (outcome IN
    ('OK','DENIED','FAILED','ADMITTED','COMPLETED','ABORTED','UNKNOWN')),
  reason text CHECK (reason ~ '^[A-Z_]{1,32}$'),
  transferred bigint CHECK (transferred >= 0),
  CHECK (actor <> 'TOKEN' OR token_id IS NOT NULL),
  CHECK (outcome NOT IN ('DENIED','FAILED') OR reason IS NOT NULL),
  CHECK ((action = 'DOWNLOAD' AND outcome <> 'OK')
      OR (action <> 'DOWNLOAD' AND outcome IN ('OK','DENIED','FAILED'))),
  UNIQUE (space_id,op_id,outcome)
);
CREATE UNIQUE INDEX audit_terminal ON audit_event(space_id,op_id) WHERE outcome <> 'ADMITTED';
CREATE INDEX audit_history ON audit_event(space_id,occurred_at DESC,id DESC);
