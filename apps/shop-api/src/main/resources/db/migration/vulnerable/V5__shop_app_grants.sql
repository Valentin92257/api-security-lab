-- Grant minimal runtime DML and sequence USAGE permissions to shop_app when present.
DO
$$
    BEGIN
        IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'shop_app') THEN
            GRANT USAGE ON SCHEMA public TO shop_app;
            GRANT SELECT ON TABLE public.products TO shop_app;
            GRANT SELECT, INSERT ON TABLE public.users, public.orders, public.order_items TO shop_app;
            GRANT SELECT, UPDATE ON TABLE public.coupons TO shop_app;
            GRANT SELECT, INSERT, UPDATE ON TABLE public.carts TO shop_app;
            GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.cart_items TO shop_app;
            GRANT USAGE ON SEQUENCE public.users_id_seq, public.carts_id_seq, public.orders_id_seq TO shop_app;
        END IF;
    END
$$;
