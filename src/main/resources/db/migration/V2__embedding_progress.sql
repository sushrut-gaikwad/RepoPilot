-- Progress of the EMBEDDING stage, so the UI can show a real progress bar.
ALTER TABLE repository ADD COLUMN chunks_embedded INT NOT NULL DEFAULT 0;
