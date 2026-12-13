ALTER TABLE lessons
    ADD COLUMN IF NOT EXISTS media_status VARCHAR(20) NOT NULL DEFAULT 'NONE';

UPDATE lessons
SET media_status = 'READY'
WHERE content_url IS NOT NULL
  AND media_status = 'NONE';
