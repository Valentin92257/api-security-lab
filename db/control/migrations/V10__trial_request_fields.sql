ALTER TABLE control.trials
    ADD COLUMN requested_name varchar(100)
        CHECK (requested_name IS NULL OR char_length(requested_name) BETWEEN 1 AND 100),
    ADD COLUMN requested_business_time_base timestamptz;
