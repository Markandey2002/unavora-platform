-- V23: SEO blog. Extends the existing Insights articles (V13/V16) instead of adding a second article system.
-- Additive only: no row is deleted or rewritten, nothing is published, and every existing value stays valid. The
-- previous application version keeps working on this schema (it simply does not show scheduled articles).

-- ---------- 1. categories and statuses ----------
-- Blog categories: news, investment, noida, lucknow, prayagraj, buying_guide, commercial. The earlier Insights
-- categories remain valid for articles that already use them.
ALTER TABLE articles DROP CONSTRAINT ck_articles_category;
ALTER TABLE articles ADD CONSTRAINT ck_articles_category CHECK (category IN
    ('news','investment','noida','lucknow','prayagraj','buying_guide','commercial',
     'market','guide','education','location','company'));

-- scheduled = approved for a future published_at. The public queries compare published_at with now(), so an article
-- becomes visible at its time without a background job.
ALTER TABLE articles DROP CONSTRAINT ck_articles_status;
ALTER TABLE articles ADD CONSTRAINT ck_articles_status CHECK (status IN ('draft','in_review','scheduled','published','archived'));
ALTER TABLE articles DROP CONSTRAINT ck_articles_published;
ALTER TABLE articles ADD CONSTRAINT ck_articles_published CHECK (status NOT IN ('published','scheduled') OR published_at IS NOT NULL);

-- ---------- 2. editorial review and the public "updated" date ----------
-- reviewed_by/at: the person who confirmed the facts when publishing or scheduling (NULL for articles published before V23).
-- content_updated_at: last change of the text after publication (updated_at also moves for technical changes).
ALTER TABLE articles ADD COLUMN reviewed_by uuid REFERENCES users(id);
ALTER TABLE articles ADD COLUMN reviewed_at timestamptz;
ALTER TABLE articles ADD COLUMN content_updated_at timestamptz;
CREATE INDEX idx_articles_category_published ON articles (category, published_at DESC) WHERE status IN ('published','scheduled');

-- ---------- 3. SEO fields and tags, per language ----------
ALTER TABLE article_translations
    ADD COLUMN seo_title        varchar(120),
    ADD COLUMN meta_description varchar(320),
    ADD COLUMN canonical_url    varchar(500),   -- only for an article first published elsewhere; NULL = its own address
    ADD COLUMN cover_alt        varchar(250),   -- overrides the library image's alt text for this article
    ADD COLUMN tags             text[] NOT NULL DEFAULT '{}',
    ADD CONSTRAINT ck_article_tr_canonical CHECK (canonical_url IS NULL OR canonical_url ~ '^https://[^\s"<>]+$'),
    ADD CONSTRAINT ck_article_tr_tags CHECK (cardinality(tags) <= 10);
CREATE INDEX idx_article_translations_tags ON article_translations USING gin (tags);

-- ---------- 4. earlier addresses of published articles ----------
-- When the slug of an article that has been public changes, the old address keeps redirecting to it.
CREATE TABLE article_slug_redirects (
    language    char(2) NOT NULL,
    slug        varchar(200) NOT NULL,
    article_id  uuid NOT NULL REFERENCES articles(id) ON DELETE CASCADE,
    created_at  timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (language, slug),
    CONSTRAINT ck_article_redirect_lang CHECK (language IN ('en','hi'))
);
CREATE INDEX idx_article_slug_redirects_article ON article_slug_redirects (article_id);
