CREATE INDEX idx_auth_refresh_token_revoked_at
    ON auth_refresh_token (revoked_at);
