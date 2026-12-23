package com.unavora.content.internal;

import com.unavora.identity.AccessService;
import com.unavora.platform.ApiException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Blog articles in the CRM. Same workflow as the rest of the CMS: cms.manage writes drafts and submits them for review;
 * cms.publish publishes, schedules, unpublishes and archives, and is needed to edit an article that is live or
 * scheduled. Publishing always needs a person who confirms the facts were checked; there is no automatic publishing.
 */
@RestController
class StaffArticleController {
    private static final String BASE = "/internal/v1/staff/content/articles";
    private static final String BEARER = "/api/v1/staff/content/articles";
    /** A scheduled article whose time has come is live, so staff see it as published. */
    private static final String STATUS = "CASE WHEN a.status = 'scheduled' AND a.published_at <= now() THEN 'published' ELSE a.status END";
    private static final Set<String> STATUSES = Set.of("draft", "in_review", "scheduled", "published", "archived");

    private final JdbcClient jdbc;
    private final AccessService access;

    StaffArticleController(JdbcClient jdbc, AccessService access) {
        this.jdbc = jdbc;
        this.access = access;
    }

    record Translation(String title, String slug, String excerpt, String body, String seoTitle, String metaDescription,
                       String canonicalUrl, String coverAlt, List<String> tags) {}

    record ArticleBody(String kind, String category, String authorName, String youtubeId, Translation en, Translation hi,
                       Boolean featured, UUID coverMediaId, String videoDescription) {}

    record ArticleRow(UUID id, String kind, String category, String status, String titleEn, String slugEn, boolean hasHindi,
                      String authorName, OffsetDateTime publishedAt, OffsetDateTime updatedAt) {}

    record ArticleFull(UUID id, String kind, String category, String status, String authorName, String youtubeId,
                       OffsetDateTime publishedAt, Translation en, Translation hi, boolean featured, UUID coverMediaId, String videoDescription,
                       String reviewedBy, OffsetDateTime reviewedAt, boolean canPublish, boolean canEdit) {}

    @GetMapping({BASE, BEARER})
    @PreAuthorize("@access.has('cms.manage')")
    List<ArticleRow> articles() {
        return jdbc.sql("SELECT a.id, a.kind, a.category, " + STATUS + """
                , en.title, en.slug, (hi.article_id IS NOT NULL), a.author_name, a.published_at, a.updated_at
                FROM articles a JOIN article_translations en ON en.article_id = a.id AND en.language = 'en'
                LEFT JOIN article_translations hi ON hi.article_id = a.id AND hi.language = 'hi'
                ORDER BY a.updated_at DESC LIMIT 500""")
                .query((rs, n) -> new ArticleRow(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getBoolean(7), rs.getString(8), rs.getObject(9, OffsetDateTime.class),
                        rs.getObject(10, OffsetDateTime.class))).list();
    }

    @GetMapping({BASE + "/{id}", BEARER + "/{id}"})
    @PreAuthorize("@access.has('cms.manage')")
    ArticleFull article(@PathVariable UUID id) {
        boolean publisher = access.has("cms.publish");
        Translation en = translation(id, "en"), hi = translation(id, "hi");
        return jdbc.sql("SELECT a.kind, a.category, " + STATUS + """
                , a.author_name, a.youtube_id, a.published_at, a.is_featured, a.cover_media_id, a.video_description, u.full_name, a.reviewed_at
                FROM articles a LEFT JOIN users u ON u.id = a.reviewed_by WHERE a.id = :id""").param("id", id)
                .query((rs, n) -> new ArticleFull(id, rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5),
                        rs.getObject(6, OffsetDateTime.class), en, hi, rs.getBoolean(7), rs.getObject(8, UUID.class), rs.getString(9),
                        rs.getString(10), rs.getObject(11, OffsetDateTime.class), publisher, publisher || !approved(rs.getString(3)))).optional()
                .orElseThrow(StaffArticleController::notFound);
    }

    @PostMapping({BASE, BEARER})
    @PreAuthorize("@access.has('cms.manage')")
    @Transactional
    ResponseEntity<Map<String, Object>> createArticle(@RequestBody ArticleBody b) {
        Map<String, Translation> texts = validate(b, null);
        UUID me = me();
        UUID id = jdbc.sql("""
                INSERT INTO articles (kind, category, author_name, youtube_id, created_by, updated_by)
                VALUES (:k, :c, :a, :y, :me, :me) RETURNING id""")
                .param("k", b.kind()).param("c", b.category()).param("a", b.authorName().trim()).param("y", blank(b.youtubeId()))
                .param("me", me).query(UUID.class).single();
        saveTranslations(id, texts);
        saveExtras(id, b);
        audit(me, "article.created", id);
        return ResponseEntity.status(HttpStatus.CREATED).body(Map.of("id", id));
    }

    private record State(String status, OffsetDateTime publishedAt, String category, UUID cover) {
        boolean wasPublic() { return publishedAt != null && !publishedAt.isAfter(OffsetDateTime.now()); }
    }

    /** Locks the row, so an edit and a publication of the same article cannot interleave. */
    private State lock(UUID id) {
        return jdbc.sql("SELECT " + STATUS + ", a.published_at, a.category, a.cover_media_id FROM articles a WHERE a.id = :id FOR UPDATE").param("id", id)
                .query((rs, n) -> new State(rs.getString(1), rs.getObject(2, OffsetDateTime.class), rs.getString(3), rs.getObject(4, UUID.class))).optional()
                .orElseThrow(StaffArticleController::notFound);
    }

    private static boolean approved(String status) { return "published".equals(status) || "scheduled".equals(status); }

    @PutMapping({BASE + "/{id}", BEARER + "/{id}"})
    @PreAuthorize("@access.has('cms.manage')")
    @Transactional
    ArticleFull updateArticle(@PathVariable UUID id, @RequestBody ArticleBody b) {
        State was = lock(id);
        boolean publisher = access.has("cms.publish");
        if (approved(was.status()) && !publisher) throw publisherOnly();
        Map<String, Translation> texts = validate(b, was.category());
        Map<String, Translation> before = new LinkedHashMap<>();
        for (String l : List.of("en", "hi")) {
            Translation t = translation(id, l);
            if (t != null) before.put(l, t);
        }
        // A submitted text that its author changes again must be submitted again: reviewers approve what they have read.
        boolean backToDraft = "in_review".equals(was.status()) && !publisher;
        jdbc.sql("""
                UPDATE articles SET kind = :k, category = :c, author_name = :a, youtube_id = :y, updated_by = :me,
                       status = CASE WHEN :draft THEN 'draft' ELSE status END,
                       content_updated_at = CASE WHEN :changed THEN now() ELSE content_updated_at END
                WHERE id = :id""")
                .param("k", b.kind()).param("c", b.category()).param("a", b.authorName().trim()).param("y", blank(b.youtubeId()))
                .param("draft", backToDraft).param("changed", was.wasPublic() && !before.equals(texts))
                .param("me", me()).param("id", id).update();
        jdbc.sql("DELETE FROM article_translations WHERE article_id = :id").param("id", id).update();
        saveTranslations(id, texts);
        if (was.wasPublic()) keepOldAddresses(id, before, texts);
        saveExtras(id, b);
        audit(me(), "article.updated", id);
        return article(id);
    }

    /** An address that has been public keeps working: it redirects to the article (or to its other language). */
    private void keepOldAddresses(UUID id, Map<String, Translation> before, Map<String, Translation> after) {
        before.forEach((l, t) -> {
            if (after.get(l) != null && after.get(l).slug().equals(t.slug())) return;
            jdbc.sql("INSERT INTO article_slug_redirects (language, slug, article_id) VALUES (:l, :s, :id) ON CONFLICT (language, slug) DO UPDATE SET article_id = EXCLUDED.article_id")
                    .param("l", l).param("s", t.slug()).param("id", id).update();
        });
    }

    record StatusBody(String status, OffsetDateTime publishAt, Boolean factsChecked) {}

    @PostMapping({BASE + "/{id}/status", BEARER + "/{id}/status"})
    @PreAuthorize("@access.has('cms.manage')")
    @Transactional
    ArticleFull articleStatus(@PathVariable UUID id, @RequestBody StatusBody b) {
        String st = b == null ? null : b.status();
        if (st == null || !STATUSES.contains(st)) throw bad("Choose draft, in_review, scheduled, published or archived");
        State was = lock(id);
        boolean publisher = access.has("cms.publish");
        // Writers move their own work between draft and review; everything else is the publisher's decision.
        boolean writerMove = ("in_review".equals(st) && "draft".equals(was.status())) || ("draft".equals(st) && "in_review".equals(was.status()));
        if (!publisher && !writerMove) throw publisherOnly();
        if ("in_review".equals(st) && !"draft".equals(was.status())) throw new ApiException(HttpStatus.CONFLICT, "not_draft", "Only a draft can be submitted");
        OffsetDateTime now = OffsetDateTime.now();
        OffsetDateTime publishedAt = was.wasPublic() ? was.publishedAt() : null;   // a future date is dropped when the plan is cancelled
        if (approved(st)) {
            if (!Boolean.TRUE.equals(b.factsChecked())) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "facts_not_checked", "Confirm that you have read the article and checked its facts");
            }
            requireApprovedCover(was.cover());
            if ("scheduled".equals(st)) {
                if (b.publishAt() == null || !b.publishAt().isAfter(now.plus(Duration.ofMinutes(1))) || b.publishAt().isAfter(now.plusDays(366))) {
                    throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "invalid_publish_time", "Choose a future date and time, up to one year ahead");
                }
                publishedAt = b.publishAt();
            } else if (publishedAt == null) {
                publishedAt = now;
            }
        }
        jdbc.sql("""
                UPDATE articles SET status = :st, updated_by = :me, published_at = :at,
                       reviewed_by = CASE WHEN :approved THEN :me ELSE reviewed_by END,
                       reviewed_at = CASE WHEN :approved THEN now() ELSE reviewed_at END
                WHERE id = :id""")
                .param("st", st).param("me", me()).param("at", publishedAt, java.sql.Types.TIMESTAMP_WITH_TIMEZONE)
                .param("approved", approved(st)).param("id", id).update();
        audit(me(), "article." + st, id);
        return article(id);
    }

    private void requireApprovedCover(UUID cover) {
        if (cover == null) return;
        if (jdbc.sql("SELECT count(*) FROM site_media WHERE id = :m AND approved_at IS NOT NULL AND is_public").param("m", cover).query(Integer.class).single() == 0) {
            throw new ApiException(HttpStatus.CONFLICT, "image_not_approved", "The featured image is not approved yet");
        }
    }

    /** Checks the request and returns the cleaned texts by language. An old category is accepted only where already used. */
    private Map<String, Translation> validate(ArticleBody b, String currentCategory) {
        if (b == null || b.kind() == null || !PublicContentController.KINDS.contains(b.kind())) throw bad("Choose article or video");
        if (b.category() == null || !(PublicContentController.BLOG_CATEGORIES.contains(b.category()) || b.category().equals(currentCategory))) throw bad("Choose a category");
        if (b.authorName() == null || b.authorName().isBlank() || b.authorName().length() > 120) throw bad("Author name is required");
        boolean noVideo = b.youtubeId() == null || b.youtubeId().isBlank();
        if (noVideo && "video".equals(b.kind())) throw bad("Enter the 11-character YouTube video id");
        if (!noVideo && !b.youtubeId().trim().matches("[A-Za-z0-9_-]{11}")) throw bad("Invalid YouTube video id");
        Map<String, Translation> m = new LinkedHashMap<>();
        Translation en = clean(b.en()), hi = clean(b.hi());
        if (en == null) throw bad("English title and text are required");
        m.put("en", en);
        if (hi != null) m.put("hi", hi);
        return m;
    }

    private static Translation clean(Translation t) {
        if (t == null || t.title() == null || t.title().isBlank()) return null;
        if (t.title().trim().length() > 200) throw bad("Title is too long");
        if (t.slug() == null || !t.slug().matches("[a-z0-9]+(-[a-z0-9]+)*") || t.slug().length() > 200) throw bad("Slug: lowercase letters, numbers and hyphens");
        if (t.body() == null || t.body().isBlank() || t.body().length() > 50000) throw bad("Article text is required");
        String canonical = limited(t.canonicalUrl(), 500, "Canonical URL");
        if (canonical != null && !canonical.matches("https://[^\\s\"<>]+")) throw bad("Canonical URL must start with https://");
        List<String> tags = new ArrayList<>();
        for (String raw : Objects.requireNonNullElse(t.tags(), List.<String>of())) {
            String tag = raw == null ? "" : raw.trim().replaceAll("\\s+", " ");
            if (tag.isEmpty() || tags.stream().anyMatch(tag::equalsIgnoreCase)) continue;
            if (tag.length() > 40) throw bad("A tag has at most 40 characters");
            tags.add(tag);
        }
        if (tags.size() > 10) throw bad("Use at most 10 tags");
        return new Translation(t.title().trim(), t.slug(), limited(t.excerpt(), 400, "Summary"), t.body().trim(), limited(t.seoTitle(), 120, "SEO title"),
                limited(t.metaDescription(), 320, "Meta description"), canonical, limited(t.coverAlt(), 250, "Image alt text"), List.copyOf(tags));
    }

    private static String limited(String s, int max, String name) {
        String v = blank(s);
        if (v != null && v.length() > max) throw bad(name + " is too long (" + max + ")");
        return v;
    }

    private void saveTranslations(UUID id, Map<String, Translation> texts) {
        texts.forEach((l, t) -> {
            int clash = jdbc.sql("""
                    SELECT (SELECT count(*) FROM article_translations WHERE language = :l AND slug = :s AND article_id <> :id)
                         + (SELECT count(*) FROM article_slug_redirects WHERE language = :l AND slug = :s AND article_id <> :id)""")
                    .param("l", l).param("s", t.slug()).param("id", id).query(Integer.class).single();
            if (clash > 0) throw new ApiException(HttpStatus.CONFLICT, "slug_taken", "This slug is already used");
            jdbc.sql("DELETE FROM article_slug_redirects WHERE language = :l AND slug = :s").param("l", l).param("s", t.slug()).update();
            jdbc.sql("""
                    INSERT INTO article_translations (article_id, language, title, slug, excerpt, body, seo_title, meta_description, canonical_url, cover_alt, tags)
                    VALUES (:id, :l, :t, :s, :e, :b, :st, :md, :cu, :ca, :tags)""")
                    .param("id", id).param("l", l).param("t", t.title()).param("s", t.slug()).param("e", t.excerpt()).param("b", t.body())
                    .param("st", t.seoTitle()).param("md", t.metaDescription()).param("cu", t.canonicalUrl()).param("ca", t.coverAlt())
                    .param("tags", t.tags().toArray(String[]::new)).update();
        });
    }

    /** Featured (one article at a time, the publisher's choice), cover image from the site library, video description. */
    private void saveExtras(UUID id, ArticleBody b) {
        if (b.coverMediaId() != null && jdbc.sql("SELECT count(*) FROM site_media WHERE id = :m").param("m", b.coverMediaId()).query(Integer.class).single() == 0) {
            throw bad("Unknown cover image");
        }
        jdbc.sql("UPDATE articles SET cover_media_id = :c, video_description = :v WHERE id = :id")
                .param("c", b.coverMediaId()).param("v", limited(b.videoDescription(), 2000, "Video description")).param("id", id).update();
        if (!access.has("cms.publish")) return;
        boolean featured = Boolean.TRUE.equals(b.featured());
        if (featured) jdbc.sql("UPDATE articles SET is_featured = false WHERE is_featured AND id <> :id").param("id", id).update();
        jdbc.sql("UPDATE articles SET is_featured = :f WHERE id = :id").param("f", featured).param("id", id).update();
    }

    private Translation translation(UUID id, String lang) {
        return jdbc.sql("SELECT title, slug, excerpt, body, seo_title, meta_description, canonical_url, cover_alt, tags FROM article_translations WHERE article_id = :id AND language = :l")
                .param("id", id).param("l", lang)
                .query((rs, n) -> new Translation(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getString(5), rs.getString(6),
                        rs.getString(7), rs.getString(8), List.of((String[]) rs.getArray(9).getArray())))
                .optional().orElse(null);
    }

    private UUID me() { return access.currentUserId().orElseThrow(() -> new ApiException(HttpStatus.FORBIDDEN, "forbidden", "Not permitted")); }

    private void audit(UUID me, String action, UUID id) {
        jdbc.sql("INSERT INTO audit_logs (actor_user_id, actor_label, action, entity_type, entity_id) VALUES (:me, 'staff', :a, 'article', :id)")
                .param("me", me).param("a", action).param("id", id.toString()).update();
    }

    private static String blank(String s) { return s == null || s.isBlank() ? null : s.trim(); }

    private static ApiException bad(String msg) { return new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "validation_failed", msg); }

    private static ApiException notFound() { return new ApiException(HttpStatus.NOT_FOUND, "not_found", "Article not found"); }

    private static ApiException publisherOnly() {
        return new ApiException(HttpStatus.FORBIDDEN, "publisher_only", "Only staff with publishing permission can do this");
    }
}
