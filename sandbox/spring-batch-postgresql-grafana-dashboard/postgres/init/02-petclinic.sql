-- PetClinic tables used by the sample jobs, plus deterministic seed data.
-- Spring Batch's own tables are created by 01-spring-batch-schema.sql.

CREATE TABLE owners (
	id SERIAL PRIMARY KEY,
	first_name VARCHAR(30) NOT NULL,
	last_name VARCHAR(30) NOT NULL,
	address VARCHAR(255),
	city VARCHAR(80),
	telephone VARCHAR(20),
	email VARCHAR(120)
);

CREATE TABLE pets (
	id SERIAL PRIMARY KEY,
	name VARCHAR(30) NOT NULL,
	birth_date DATE,
	type VARCHAR(30) NOT NULL,
	owner_id INTEGER NOT NULL REFERENCES owners (id),
	next_vaccination_due DATE
);

CREATE TABLE visits (
	id SERIAL PRIMARY KEY,
	pet_id INTEGER NOT NULL REFERENCES pets (id),
	visit_date DATE NOT NULL,
	description VARCHAR(255)
);

-- Written by vaccinationRemindersJob (idempotent: one reminder per pet and due date)
CREATE TABLE vaccination_reminders (
	pet_id INTEGER NOT NULL REFERENCES pets (id),
	due_date DATE NOT NULL,
	owner_email VARCHAR(120) NOT NULL,
	created_at TIMESTAMP NOT NULL DEFAULT (NOW() AT TIME ZONE 'UTC'),
	PRIMARY KEY (pet_id, due_date)
);

-- Written by visitsReportJob (idempotent: upserted per month and pet type)
CREATE TABLE monthly_visit_report (
	month DATE NOT NULL,
	pet_type VARCHAR(30) NOT NULL,
	visit_count INTEGER NOT NULL,
	PRIMARY KEY (month, pet_type)
);

-- Seed data: 200 owners. Some have no email (filtered by the reminders job)
-- and some have a malformed one (skipped by the reminders job).
INSERT INTO owners (first_name, last_name, address, city, telephone, email)
SELECT
	(ARRAY['George', 'Betty', 'Eduardo', 'Harold', 'Peter', 'Jean', 'Jeff', 'Maria', 'David', 'Carlos', 'Linda', 'Rosa'])[1 + (i % 12)],
	(ARRAY['Franklin', 'Davis', 'Rodriquez', 'McTavish', 'Coleman', 'Black', 'Escobito', 'Schroeder', 'Estaban', 'Leary'])[1 + (i % 10)],
	(100 + i) || ' Main Street',
	(ARRAY['Madison', 'Sun Prairie', 'McFarland', 'Windsor', 'Monona'])[1 + (i % 5)],
	'608555' || lpad(i::text, 4, '0'),
	CASE
		WHEN i % 25 = 0 THEN NULL
		WHEN i % 40 = 0 THEN 'not-an-email'
		ELSE 'owner' || i || '@example.org'
	END
FROM generate_series(1, 200) AS i;

-- Seed data: one or two pets per owner, vaccinations due between 10 days ago and 50 days ahead
INSERT INTO pets (name, birth_date, type, owner_id, next_vaccination_due)
SELECT
	(ARRAY['Leo', 'Basil', 'Rosy', 'Jewel', 'Iggy', 'George', 'Samantha', 'Max', 'Lucky', 'Mulligan', 'Freddy', 'Sly'])[1 + ((o.id + k) % 12)],
	CURRENT_DATE - ((o.id * 37 + k * 91) % 3000),
	(ARRAY['cat', 'dog', 'lizard', 'snake', 'bird', 'hamster'])[1 + ((o.id + k) % 6)],
	o.id,
	CURRENT_DATE + (((o.id * 13 + k * 7) % 60) - 10)
FROM owners o
CROSS JOIN generate_series(1, 2) AS k
WHERE k = 1 OR o.id % 3 <> 0;

-- Seed data: six visits per pet over the last ~two years
INSERT INTO visits (pet_id, visit_date, description)
SELECT
	p.id,
	CURRENT_DATE - ((p.id * 53 + v * 97) % 700),
	(ARRAY['rabies shot', 'neutered', 'spayed', 'checkup', 'dental cleaning', 'vaccination', 'injury follow-up'])[1 + ((p.id + v) % 7)]
FROM pets p
CROSS JOIN generate_series(1, 6) AS v;
