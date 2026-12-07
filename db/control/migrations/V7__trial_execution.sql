ALTER TABLE control.trials ADD COLUMN cancel_requested boolean NOT NULL DEFAULT false;
GRANT UPDATE (planned_steps, finished_steps, cancel_requested) ON control.trials TO control_app;

CREATE TABLE control.trial_reports (
    trial_id uuid PRIMARY KEY REFERENCES control.trials (trial_id),
    report jsonb NOT NULL
);
GRANT SELECT, INSERT ON control.trial_reports TO control_app;
