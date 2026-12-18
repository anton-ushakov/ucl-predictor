-- Матч попал в тур подборкой «Топ-матчи», а не руками. Такие матчи подборка может
-- заменить по свежей таблице, пока тур не открылся участникам и на него никто не загадал.
-- Добавленные руками не трогаются никогда.
ALTER TABLE round_matches ADD COLUMN auto_selected BOOLEAN NOT NULL DEFAULT FALSE;

-- Уже собранные будущие туры подборки: руками в них, по всей видимости, ничего не
-- добавляли, а прогнозов на них ещё нет — их состав можно пересобирать.
UPDATE round_matches rm
SET auto_selected = TRUE
FROM group_rounds gr
WHERE gr.group_id = rm.group_id
  AND gr.round_key = rm.round_week
  AND gr.source_key LIKE 'TOP:%'
  AND NOT EXISTS (
      SELECT 1 FROM round_matches rm2
      JOIN predictions p ON p.match_id = rm2.match_id AND p.group_id = rm2.group_id
      WHERE rm2.group_id = rm.group_id AND rm2.round_week = rm.round_week);
