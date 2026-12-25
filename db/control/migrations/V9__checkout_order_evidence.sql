ALTER TABLE control.step_results DROP CONSTRAINT step_results_order_evidence_check;

ALTER TABLE control.step_results ADD CONSTRAINT step_results_order_evidence_check CHECK (
    order_evidence IS NULL OR (
        (
            (method = 'GET' AND route ~ '^/api/v1/orders/[1-9][0-9]*$' AND status = 200)
            OR (method = 'POST' AND route = '/api/v1/orders' AND status = 201)
        )
        AND outcome = 'RESPONSE'
        AND jsonb_typeof(order_evidence) = 'object'
    )
);
