-- V2 seeded a publicly known admin (admin@lms.com / admin123).
-- Disable it unless its password was already changed. Real admins are created
-- by AdminBootstrap from environment variables.
UPDATE users
SET enabled = FALSE
WHERE email = 'admin@lms.com'
  AND password = '$2a$12$UfHmeTQZu2NTQQfLYMfR4.VOnKEFXnHrYqHNLDrOF1gwAhymv2SHO';