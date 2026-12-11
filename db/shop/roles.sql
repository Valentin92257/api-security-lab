\getenv shop_password LAB_SHOP_DB_PASSWORD
\getenv migration_password LAB_SHOP_MIGRATION_PASSWORD
SELECT format('CREATE ROLE shop_app LOGIN NOINHERIT PASSWORD %L', :'shop_password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'shop_app')
\gexec
SELECT format('CREATE ROLE shop_migrator LOGIN NOINHERIT PASSWORD %L', :'migration_password')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'shop_migrator')
\gexec

\connect vulnerable
REVOKE ALL ON DATABASE vulnerable FROM PUBLIC;
GRANT CONNECT ON DATABASE vulnerable TO shop_app, shop_migrator;
GRANT CREATE ON DATABASE vulnerable TO shop_migrator;
REVOKE ALL ON SCHEMA public FROM PUBLIC;
ALTER SCHEMA public OWNER TO shop_migrator;
GRANT USAGE ON SCHEMA public TO shop_app;
DO
$$
    DECLARE
        tbl text;
    BEGIN
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'fixture_admin') THEN
            GRANT CONNECT ON DATABASE vulnerable TO fixture_admin;
            GRANT USAGE ON SCHEMA public TO fixture_admin;
        END IF;
        FOREACH tbl IN ARRAY ARRAY [
            'flyway_schema_history',
            'users', 'products', 'coupons', 'carts', 'cart_items', 'orders', 'order_items'
            ]
            LOOP
                IF to_regclass(format('public.%I', tbl)) IS NOT NULL THEN
                    EXECUTE format('ALTER TABLE public.%I OWNER TO shop_migrator', tbl);
                END IF;
            END LOOP;
        IF to_regprocedure('public.check_business_invariants(jsonb)') IS NOT NULL THEN
            ALTER FUNCTION public.check_business_invariants(jsonb) OWNER TO shop_migrator;
        END IF;
    END
$$;

\connect protected
REVOKE ALL ON DATABASE protected FROM PUBLIC;
GRANT CONNECT ON DATABASE protected TO shop_app, shop_migrator;
GRANT CREATE ON DATABASE protected TO shop_migrator;
REVOKE ALL ON SCHEMA public FROM PUBLIC;
ALTER SCHEMA public OWNER TO shop_migrator;
GRANT USAGE ON SCHEMA public TO shop_app;
DO
$$
    DECLARE
        tbl text;
    BEGIN
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'fixture_admin') THEN
            GRANT CONNECT ON DATABASE protected TO fixture_admin;
            GRANT USAGE ON SCHEMA public TO fixture_admin;
        END IF;
        FOREACH tbl IN ARRAY ARRAY [
            'flyway_schema_history',
            'users', 'products', 'coupons', 'carts', 'cart_items', 'orders', 'order_items'
            ]
            LOOP
                IF to_regclass(format('public.%I', tbl)) IS NOT NULL THEN
                    EXECUTE format('ALTER TABLE public.%I OWNER TO shop_migrator', tbl);
                END IF;
            END LOOP;
        IF to_regprocedure('public.check_business_invariants(jsonb)') IS NOT NULL THEN
            ALTER FUNCTION public.check_business_invariants(jsonb) OWNER TO shop_migrator;
        END IF;
    END
$$;
