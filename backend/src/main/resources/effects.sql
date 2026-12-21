WITH RECURSIVE moment AS MATERIALIZED (SELECT clock_timestamp() AS ts), branch AS (
  SELECT id FROM node WHERE space_id=:space AND id=:source
  UNION
  SELECT n.id FROM node n JOIN branch b ON b.id=n.parent_id WHERE n.space_id=:space
), parents(side,id,parent_id,depth) AS (
  SELECT s.side,n.id,n.parent_id,0
  FROM (VALUES ('old',CAST(:old_parent AS uuid)),('new',CAST(:dest AS uuid))) s(side,k)
  JOIN node n ON n.space_id=:space AND n.id=s.k AND n.kind='D'
  UNION ALL
  SELECT p.side,n.id,n.parent_id,p.depth+1
  FROM parents p JOIN node n ON n.space_id=:space AND n.id=p.parent_id AND n.kind='D'
  WHERE p.depth < :max_depth
), checked AS (
  -- Один родитель на узел. Из цикла нельзя дойти до корня с NULL-родителем.
  SELECT count(DISTINCT side)=2 AS complete FROM parents
  WHERE id=:space AND parent_id IS NULL AND depth<=:max_depth
), delta AS (
  SELECT id,min(side) AS side FROM parents GROUP BY id HAVING count(*)=1
)
SELECT t.id,t.mode,CASE WHEN d.side='old' THEN 'LOSE' ELSE 'GAIN' END AS effect
FROM api_token t JOIN delta d ON d.id=t.root_id
WHERE (SELECT complete FROM checked)
  AND t.space_id=:space AND t.closed_at IS NULL AND t.issued_at<=(SELECT ts FROM moment) AND t.expires_at>(SELECT ts FROM moment)
UNION ALL
SELECT t.id,t.mode,'FOLLOW' FROM api_token t JOIN branch b ON t.root_id=b.id
WHERE t.space_id=:space AND t.closed_at IS NULL
  AND t.issued_at<=(SELECT ts FROM moment) AND t.expires_at>(SELECT ts FROM moment)
UNION ALL
-- Не путать ошибку с допустимым пустым набором изменений. Запретить Q07.
SELECT NULL::uuid,NULL::text,'INVALID_TREE' WHERE NOT (SELECT complete FROM checked)
ORDER BY id;
