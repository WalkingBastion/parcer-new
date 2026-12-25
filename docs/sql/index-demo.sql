INSERT INTO vacancies (url, title, city, posted_date, created_at, updated_at)
SELECT 'http://bulk.example/' || X, 'Title ' || X, 'City' || MOD(X, 1000), '2026-10-01', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP
FROM SYSTEM_RANGE(1, 200000);

EXPLAIN ANALYZE SELECT id, title FROM vacancies WHERE city = 'City42';

DROP INDEX idx_vacancy_city;

EXPLAIN ANALYZE SELECT id, title FROM vacancies WHERE city = 'City42';

CREATE INDEX idx_vacancy_city ON vacancies (city);

EXPLAIN ANALYZE SELECT id, title FROM vacancies WHERE city = 'City42';
