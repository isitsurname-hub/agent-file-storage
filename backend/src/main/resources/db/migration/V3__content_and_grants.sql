GRANT UPDATE (used_bytes) ON workspace TO storage_runtime;
GRANT INSERT (content_id, revision), UPDATE (parent_id, content_id, revision), DELETE ON node TO storage_runtime;
GRANT INSERT (space_id, id, byte_count, sha256), UPDATE (retired_at), DELETE ON content_object TO storage_runtime;
GRANT SELECT, INSERT (space_id, id, root_id, label, mode, verifier, issued_at, expires_at),
  UPDATE (root_id, closed_at, close_reason) ON api_token TO storage_runtime;
GRANT INSERT (token_id, transferred) ON audit_event TO storage_runtime;
