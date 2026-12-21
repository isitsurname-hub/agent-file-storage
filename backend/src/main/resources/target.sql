WITH RECURSIVE up AS (
  SELECT id,parent_id,name,kind,0 AS depth,ARRAY[id] AS seen,false AS cycle
  FROM node WHERE space_id=:space AND id=:target
  UNION ALL
  SELECT p.id,p.parent_id,p.name,p.kind,u.depth+1,array_append(u.seen,p.id),p.id=ANY(u.seen)
  FROM up u JOIN node p ON p.space_id=:space AND p.id=u.parent_id
  WHERE NOT u.cycle AND u.depth <= :max_depth
), checked AS (
  SELECT CASE
    WHEN NOT coalesce(:max_depth >= 0,false) THEN 'INVALID_LIMIT'
    WHEN count(*)=0 THEN 'NOT_FOUND'
    WHEN bool_or(cycle) THEN 'CYCLE'
    WHEN bool_or(depth>:max_depth AND parent_id IS NOT NULL) THEN 'TRUNCATED'
    WHEN NOT bool_or(id=:space AND parent_id IS NULL AND kind='D') THEN 'ROOT_UNREACHABLE'
    WHEN max(depth)>:max_depth THEN 'TOO_DEEP'
    ELSE 'OK' END AS status,
    array_agg(id ORDER BY depth) AS chain, max(depth) AS depth,
    min(depth) FILTER (WHERE id=:anchor) AS anchor_depth
  FROM up
)
SELECT CASE WHEN status='OK' THEN chain END AS chain_to_root,
       CASE WHEN status='OK' THEN depth END AS depth,
       status='OK' AS valid_tree,
       status='OK' AND anchor_depth IS NOT NULL AS in_scope,
       CASE WHEN status='OK' AND anchor_depth IS NOT NULL THEN
         (SELECT string_agg(u.name,'/' ORDER BY u.depth DESC) FROM up u WHERE u.depth<c.anchor_depth)
       END AS relative_path,
       status
FROM checked c;
