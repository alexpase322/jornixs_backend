-- Read-only checks to run in production before adding unique constraints.
-- Every query should return no rows. Nothing here changes data.

-- 1. The same work week created more than once for a company
SELECT w.company_id, w.start_date, w.end_date,
       COUNT(*) AS copies, MIN(w.id) AS first_id, MAX(w.id) AS last_id
FROM work_weeks w
GROUP BY w.company_id, w.start_date, w.end_date
HAVING COUNT(*) > 1
ORDER BY w.company_id, w.start_date;

-- 2. How many time logs hang from each copy of a duplicated week
SELECT w.company_id, w.start_date, w.id AS work_week_id, COUNT(t.id) AS time_logs
FROM work_weeks w
LEFT JOIN time_logs t ON t.work_week_id = w.id
WHERE EXISTS (SELECT 1 FROM work_weeks o
              WHERE o.company_id = w.company_id AND o.start_date = w.start_date
                AND o.end_date = w.end_date AND o.id <> w.id)
GROUP BY w.company_id, w.start_date, w.id
ORDER BY w.company_id, w.start_date, w.id;

-- 3. Weeks of one company that overlap without being equal, or are not Monday to Sunday
SELECT a.company_id, a.id AS week_a, a.start_date AS start_a, a.end_date AS end_a,
       b.id AS week_b, b.start_date AS start_b, b.end_date AS end_b
FROM work_weeks a
JOIN work_weeks b ON b.company_id = a.company_id AND b.id > a.id
                 AND b.start_date <= a.end_date AND b.end_date >= a.start_date
WHERE a.start_date <> b.start_date OR a.end_date <> b.end_date
ORDER BY a.company_id, a.start_date;

SELECT w.id, w.company_id, w.start_date, w.end_date
FROM work_weeks w
WHERE EXTRACT(ISODOW FROM w.start_date) <> 1 OR w.end_date - w.start_date <> 6
ORDER BY w.company_id, w.start_date;

-- 4. More than one timesheet for the same worker and week
SELECT s.user_id, s.work_week_id, COUNT(*) AS copies, MIN(s.id) AS first_id, MAX(s.id) AS last_id
FROM weekly_timesheets s
GROUP BY s.user_id, s.work_week_id
HAVING COUNT(*) > 1
ORDER BY s.user_id, s.work_week_id;

-- 5. More than one current workplace for the same worker
SELECT a.user_id, COUNT(*) AS current_assignments
FROM user_work_assignments a
WHERE a.is_current = true
GROUP BY a.user_id
HAVING COUNT(*) > 1
ORDER BY a.user_id;
