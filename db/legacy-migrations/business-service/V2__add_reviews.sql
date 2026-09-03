-- Flyway V2: add reviews table to business-service
-- Database: booksy_platform

CREATE TABLE IF NOT EXISTS reviews (
    id          BIGSERIAL PRIMARY KEY,
    business_id BIGINT NOT NULL,
    user_id     BIGINT,
    rating      INT CHECK (rating >= 1 AND rating <= 5),
    comment     TEXT,
    created_at  TIMESTAMP DEFAULT NOW(),
    CONSTRAINT fk_reviews_business FOREIGN KEY (business_id) REFERENCES businesses (id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_reviews_business_id ON reviews (business_id);
CREATE INDEX IF NOT EXISTS idx_reviews_user_id ON reviews (user_id);
