BEGIN;
CREATE TABLE product_model (
    model_id varchar(64) PRIMARY KEY CHECK (btrim(model_id) <> ''),
    name varchar(200) NOT NULL UNIQUE CHECK (btrim(name) <> '')
);
CREATE TABLE lot (
    lot_id varchar(64) PRIMARY KEY CHECK (btrim(lot_id) <> ''),
    model_id varchar(64) NOT NULL REFERENCES product_model ON DELETE RESTRICT,
    lot_number varchar(100) NOT NULL UNIQUE CHECK (btrim(lot_number) <> '')
);
CREATE TABLE product (
    product_id varchar(64) PRIMARY KEY CHECK (btrim(product_id) <> ''),
    lot_id varchar(64) NOT NULL REFERENCES lot ON DELETE RESTRICT,
    serial_number varchar(100) NOT NULL UNIQUE CHECK (btrim(serial_number) <> '')
);
CREATE TABLE employee (
    employee_id varchar(64) PRIMARY KEY CHECK (btrim(employee_id) <> ''),
    login varchar(100) NOT NULL UNIQUE CHECK (btrim(login) <> ''),
    full_name varchar(200) NOT NULL CHECK (btrim(full_name) <> ''),
    role varchar(20) NOT NULL CHECK (role IN ('OPERATOR', 'METROLOG'))
);
CREATE TABLE recipe (
    recipe_id varchar(64) PRIMARY KEY CHECK (btrim(recipe_id) <> ''),
    model_id varchar(64) NOT NULL REFERENCES product_model ON DELETE RESTRICT,
    version varchar(40) NOT NULL CHECK (btrim(version) <> ''),
    approved_by varchar(64) NOT NULL REFERENCES employee ON DELETE RESTRICT,
    approved_at timestamptz NOT NULL,
    window_size integer NOT NULL CHECK (window_size > 0 AND window_size % 2 = 1),
    UNIQUE (model_id, version)
);
CREATE TABLE parameter (
    parameter_id varchar(64) PRIMARY KEY CHECK (btrim(parameter_id) <> ''),
    code varchar(100) NOT NULL UNIQUE CHECK (btrim(code) <> ''),
    name varchar(200) NOT NULL CHECK (btrim(name) <> ''),
    unit varchar(40) NOT NULL CHECK (btrim(unit) <> '')
);
CREATE TABLE recipe_limit (
    recipe_id varchar(64) NOT NULL REFERENCES recipe ON DELETE RESTRICT,
    parameter_id varchar(64) NOT NULL REFERENCES parameter ON DELETE RESTRICT,
    lower_limit double precision NOT NULL,
    upper_limit double precision NOT NULL,
    PRIMARY KEY (recipe_id, parameter_id),
    CHECK (lower_limit > 0 AND lower_limit <= upper_limit AND upper_limit < 'Infinity'::float8)
);
CREATE TABLE test_run (
    run_id varchar(64) PRIMARY KEY CHECK (btrim(run_id) <> ''),
    product_id varchar(64) NOT NULL REFERENCES product ON DELETE RESTRICT,
    recipe_id varchar(64) NOT NULL REFERENCES recipe ON DELETE RESTRICT,
    operator_id varchar(64) NOT NULL REFERENCES employee ON DELETE RESTRICT,
    started_at timestamptz NOT NULL,
    status varchar(10) NOT NULL DEFAULT 'NEW' CHECK (status IN ('NEW', 'PASS', 'FAIL', 'REVIEW')),
    peak_frequency_hz double precision,
    reason text,
    CHECK ((status = 'NEW' AND peak_frequency_hz IS NULL AND reason IS NULL)
        OR (status = 'REVIEW' AND peak_frequency_hz IS NULL AND reason IS NOT NULL AND btrim(reason) <> '')
        OR (status IN ('PASS', 'FAIL') AND peak_frequency_hz > 0
            AND peak_frequency_hz < 'Infinity'::float8 AND peak_frequency_hz IS NOT NULL
            AND reason IS NOT NULL AND btrim(reason) <> ''))
);
CREATE TABLE measurement (
    run_id varchar(64) NOT NULL REFERENCES test_run ON DELETE CASCADE,
    point_no numeric NOT NULL CHECK (point_no > 0 AND point_no = trunc(point_no)
        AND point_no < 1e38::numeric),
    frequency_hz double precision NOT NULL CHECK (frequency_hz > 0 AND frequency_hz < 'Infinity'::float8),
    acceleration_m_s2 double precision NOT NULL CHECK (acceleration_m_s2 >= 0 AND acceleration_m_s2 < 'Infinity'::float8),
    PRIMARY KEY (run_id, point_no),
    UNIQUE (run_id, frequency_hz)
);
CREATE INDEX lot_model_idx ON lot (model_id);
CREATE INDEX product_lot_idx ON product (lot_id);
CREATE INDEX recipe_approver_idx ON recipe (approved_by);
CREATE INDEX recipe_limit_parameter_idx ON recipe_limit (parameter_id);
CREATE INDEX test_run_product_time_idx ON test_run (product_id, started_at DESC, run_id DESC);
CREATE INDEX test_run_recipe_idx ON test_run (recipe_id);
CREATE INDEX test_run_operator_idx ON test_run (operator_id);
COMMIT;
