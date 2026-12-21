GRANT SELECT ON store_info, app_user, workspace, node, content_object, audit_event TO storage_runtime;
GRANT INSERT (id, login, password_hash) ON app_user TO storage_runtime;
GRANT INSERT (id, owner_id, quota_bytes), UPDATE (generation) ON workspace TO storage_runtime;
GRANT INSERT (space_id, id, parent_id, name, kind), UPDATE (name, modified_at) ON node TO storage_runtime;
GRANT INSERT (space_id, op_id, actor, action, object_id, outcome, reason) ON audit_event TO storage_runtime;
