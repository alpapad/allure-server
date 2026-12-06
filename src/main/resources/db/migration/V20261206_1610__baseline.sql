CREATE TABLE IF NOT EXISTS report_entity (
    uuid uuid NOT NULL,
    created_date_time timestamp(6) NOT NULL,
    url varchar(255) NOT NULL,
    path varchar(255) NOT NULL,
    active boolean NOT NULL,
    level bigint NOT NULL,
    size bigint NOT NULL DEFAULT 0,
    version integer NOT NULL DEFAULT 0,
    build_url varchar(255) NOT NULL DEFAULT '',
    CONSTRAINT pk_report_entity PRIMARY KEY (uuid)
);

CREATE TABLE IF NOT EXISTS app_user (
    id uuid NOT NULL,
    version bigint NOT NULL DEFAULT 0,
    username varchar(128) NOT NULL,
    display_name varchar(128) NOT NULL,
    role varchar(16) NOT NULL,
    created_at timestamp(6) with time zone NOT NULL,
    password_hash varchar(128),
    password_temporary boolean NOT NULL DEFAULT false,
    blocked boolean NOT NULL DEFAULT false,
    main_admin boolean NOT NULL DEFAULT false,
    last_login_at timestamp(6) with time zone,
    CONSTRAINT pk_app_user PRIMARY KEY (id)
);
ALTER TABLE app_user DROP CONSTRAINT IF EXISTS uk_app_user_username;
ALTER TABLE app_user ADD CONSTRAINT uk_app_user_username UNIQUE (username);

CREATE TABLE IF NOT EXISTS app_api_token (
    id uuid NOT NULL,
    version bigint NOT NULL DEFAULT 0,
    user_id uuid NOT NULL,
    name varchar(128) NOT NULL,
    token_hash varchar(64) NOT NULL,
    token_lookup varchar(16) NOT NULL,
    created_at timestamp(6) with time zone NOT NULL,
    expires_at timestamp(6) with time zone,
    last_used_at timestamp(6) with time zone,
    revoked_at timestamp(6) with time zone,
    CONSTRAINT pk_app_api_token PRIMARY KEY (id)
);
ALTER TABLE app_api_token DROP CONSTRAINT IF EXISTS uk_app_api_token_token_hash;
ALTER TABLE app_api_token ADD CONSTRAINT uk_app_api_token_token_hash UNIQUE (token_hash);
ALTER TABLE app_api_token DROP CONSTRAINT IF EXISTS fk_app_api_token_user;
ALTER TABLE app_api_token ADD CONSTRAINT fk_app_api_token_user FOREIGN KEY (user_id) REFERENCES app_user (id);
CREATE INDEX IF NOT EXISTS idx_api_token_lookup ON app_api_token (token_lookup);

CREATE TABLE IF NOT EXISTS app_system_settings (
    id uuid NOT NULL,
    version bigint NOT NULL DEFAULT 0,
    require_api_auth boolean NOT NULL,
    updated_at timestamp(6) with time zone NOT NULL,
    updated_by_username varchar(128),
    CONSTRAINT pk_app_system_settings PRIMARY KEY (id)
);
