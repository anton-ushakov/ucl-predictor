-- В товарищеском туре победитель есть, а проигравшего нет: шаурму никто не покупает.
-- Раньше итоги такого тура всё равно помечали последнее место как «покупает шаурму»,
-- и это попадало в таблицу тура, историю и счётчик «шаурмы куплено». Чиним старые итоги.
UPDATE round_results r
   SET loser = FALSE
  FROM group_rounds g
 WHERE g.group_id = r.group_id
   AND g.round_key = r.round_week
   AND g.friendly
   AND r.loser;
