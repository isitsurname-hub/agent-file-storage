WITH RECURSIVE down AS (
  SELECT id,0 AS depth,ARRAY[id] AS seen,false AS cycle
  FROM node WHERE space_id=:space AND id=:source
  UNION ALL
  SELECT n.id,d.depth+1,array_append(d.seen,n.id),n.id=ANY(d.seen)
  FROM down d JOIN node n ON n.space_id=:space AND n.parent_id=d.id
  WHERE NOT d.cycle AND d.depth <= :max_depth
), checked AS (
  SELECT max(depth) AS height, count(*) AS branch_count, CASE
    WHEN NOT coalesce(:max_depth >= 0,false) THEN 'INVALID_LIMIT'
    WHEN count(*)=0 THEN 'NOT_FOUND'
    WHEN bool_or(cycle) THEN 'CYCLE'
    WHEN EXISTS (
      SELECT 1 FROM down d JOIN node n ON n.space_id=:space AND n.parent_id=d.id
      WHERE d.depth>:max_depth
    ) THEN 'TRUNCATED'
    WHEN max(depth)>:max_depth THEN 'TOO_DEEP'
    ELSE 'OK' END AS status
  FROM down
)
SELECT CASE WHEN status='OK' THEN height END AS height,
       CASE WHEN status='OK' THEN branch_count END AS branch_count,
       status<>'OK' AS damaged, status
FROM checked;
