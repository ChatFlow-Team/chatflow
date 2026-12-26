-- Human-readable names for group conversations; existing groups receive a stable fallback.
ALTER TABLE chatflow.conversation ADD COLUMN IF NOT EXISTS group_name VARCHAR(80);
UPDATE chatflow.conversation
SET group_name = 'Groupe ' || id_conversation
WHERE nature = 'GROUPE' AND (group_name IS NULL OR BTRIM(group_name) = '');
