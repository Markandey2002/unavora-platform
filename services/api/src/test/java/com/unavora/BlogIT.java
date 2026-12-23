package com.unavora;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** Blog: who may publish, what the public can see and when, SEO fields, tags, old addresses. */
class BlogIT extends IntegrationTestBase {
    private static final String STAFF = "/api/v1/staff/content/articles";
    private static final String PUBLIC = "/api/v1/public/articles";
    private static final String WRITER = "00000000-0000-0000-0000-0000000001b1";
    private static final RequestPostProcessor DIR = bearer(DIRECTOR), WRITE = bearer(WRITER);

    @Autowired JdbcClient jdbc;

    /** A content manager: may write (cms.manage) but not publish. */
    @BeforeEach
    void writer() {
        jdbc.sql("INSERT INTO users (id, external_subject, email, full_name, status, mfa_enrolled) VALUES (cast(:s AS uuid), :s, 'writer.blog@example.test', 'Test Writer', 'active', true) ON CONFLICT DO NOTHING")
                .param("s", WRITER).update();
        jdbc.sql("INSERT INTO user_roles (user_id, role_id) SELECT cast(:s AS uuid), id FROM roles WHERE code = 'content_manager' ON CONFLICT DO NOTHING").param("s", WRITER).update();
    }

    private static String slug() { return "blog-" + UUID.randomUUID().toString().substring(0, 8); }

    private static String body(String slug, String category, String extraEn, String hi) {
        return """
                {"kind":"article","category":"%s","authorName":"UNAVORA team","en":{"title":"Title %s","slug":"%s","excerpt":"Summary","body":"Text."%s}%s}"""
                .formatted(category, slug, slug, extraEn, hi == null ? "" : ",\"hi\":" + hi);
    }

    private String create(RequestPostProcessor who, String json) throws Exception {
        return JsonPath.read(mvc.perform(post(STAFF).with(who).contentType(MediaType.APPLICATION_JSON).content(json))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
    }

    private ResultActions save(RequestPostProcessor who, String id, String json) throws Exception {
        return mvc.perform(put(STAFF + "/" + id).with(who).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private ResultActions move(RequestPostProcessor who, String id, String json) throws Exception {
        return mvc.perform(post(STAFF + "/" + id + "/status").with(who).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    private void expectPublic(String slug, boolean visible) throws Exception {
        mvc.perform(get(PUBLIC + "/" + slug + "?lang=en")).andExpect(visible ? status().isOk() : status().isNotFound());
        mvc.perform(get(PUBLIC + "?lang=en&q=" + slug)).andExpect(jsonPath("$.total").value(visible ? 1 : 0));
        mvc.perform(get(PUBLIC + "/slugs/" + slug)).andExpect(visible ? status().isOk() : status().isNotFound());
    }

    private static final String PUBLISH = "{\"status\":\"published\",\"factsChecked\":true}";

    @Test
    void writerSubmitsAndOnlyAPublisherPublishes() throws Exception {
        String slug = slug(), json = body(slug, "noida", "", null);
        String id = create(WRITE, json);
        move(WRITE, id, PUBLISH).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("publisher_only"));
        move(WRITE, id, "{\"status\":\"archived\"}").andExpect(status().isForbidden());
        move(WRITE, id, "{\"status\":\"in_review\"}").andExpect(jsonPath("$.status").value("in_review")).andExpect(jsonPath("$.canPublish").value(false));
        expectPublic(slug, false);
        // changing a submitted text takes it back to draft
        save(WRITE, id, json).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("draft"));
        move(WRITE, id, "{\"status\":\"in_review\"}").andExpect(status().isOk());

        // a person must confirm the facts; nothing is published without it
        move(DIR, id, "{\"status\":\"published\"}").andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("$.code").value("facts_not_checked"));
        expectPublic(slug, false);
        move(DIR, id, PUBLISH).andExpect(jsonPath("$.status").value("published")).andExpect(jsonPath("$.reviewedBy").isNotEmpty());
        expectPublic(slug, true);

        // live articles are the publisher's responsibility
        save(WRITE, id, json).andExpect(status().isForbidden());
        move(WRITE, id, "{\"status\":\"draft\"}").andExpect(status().isForbidden());
        move(DIR, id, "{\"status\":\"archived\"}").andExpect(status().isOk());
        expectPublic(slug, false);
    }

    @Test
    void scheduledArticleAppearsOnlyWhenItsTimeComes() throws Exception {
        String slug = slug(), id = create(DIR, body(slug, "news", "", null));
        move(DIR, id, "{\"status\":\"scheduled\",\"factsChecked\":true}").andExpect(jsonPath("$.code").value("invalid_publish_time"));
        move(DIR, id, "{\"status\":\"scheduled\",\"factsChecked\":true,\"publishAt\":\"%s\"}".formatted(OffsetDateTime.now().minusHours(1)))
                .andExpect(jsonPath("$.code").value("invalid_publish_time"));
        String plan = "{\"status\":\"scheduled\",\"factsChecked\":true,\"publishAt\":\"%s\"}".formatted(OffsetDateTime.now().plusDays(2));
        move(DIR, id, plan).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("scheduled"));
        expectPublic(slug, false);

        // cancelling the plan drops the date; scheduling again and reaching the time makes it public with no job running
        move(DIR, id, "{\"status\":\"draft\"}").andExpect(jsonPath("$.publishedAt").value(nullValue()));
        move(DIR, id, plan).andExpect(status().isOk());
        jdbc.sql("UPDATE articles SET published_at = now() - interval '1 minute' WHERE id = cast(:id AS uuid)").param("id", id).update();
        expectPublic(slug, true);
        mvc.perform(get(STAFF + "/" + id).with(DIR)).andExpect(jsonPath("$.status").value("published"));

        // "publish now" on a scheduled article does not keep the future date
        String slug2 = slug(), id2 = create(DIR, body(slug2, "news", "", null));
        move(DIR, id2, plan).andExpect(status().isOk());
        move(DIR, id2, PUBLISH).andExpect(status().isOk());
        expectPublic(slug2, true);
    }

    @Test
    void seoFieldsTagsLanguagesAndUpdatedDate() throws Exception {
        String slug = slug(), tag = "Tag " + slug;
        String extra = """
                ,"seoTitle":"SEO %s","metaDescription":"Meta text","canonicalUrl":"https://example.org/original","coverAlt":"Alt","tags":["%s"," %s ","Home loan"]"""
                .formatted(slug, tag, tag.toUpperCase());
        String hi = "{\"title\":\"शीर्षक\",\"slug\":\"%s-hi\",\"body\":\"पाठ\",\"tags\":[\"होम लोन\"]}".formatted(slug);
        String id = create(DIR, body(slug, "lucknow", extra, hi));
        move(DIR, id, PUBLISH).andExpect(status().isOk());
        String first = mvc.perform(get(PUBLIC + "/" + slug + "?lang=en"))
                .andExpect(jsonPath("$.seoTitle").value("SEO " + slug)).andExpect(jsonPath("$.metaDescription").value("Meta text"))
                .andExpect(jsonPath("$.article.canonicalUrl").value("https://example.org/original"))
                .andExpect(jsonPath("$.article.tags", contains(tag, "Home loan")))   // trimmed, duplicates removed
                .andExpect(jsonPath("$.slugs.hi").value(slug + "-hi")).andReturn().getResponse().getContentAsString();
        assertEquals((String) JsonPath.read(first, "$.article.publishedAt"), JsonPath.read(first, "$.article.updatedAt"));
        mvc.perform(get(PUBLIC).param("lang", "en").param("tag", tag)).andExpect(jsonPath("$.total").value(1));
        mvc.perform(get(PUBLIC).param("lang", "hi").param("tag", tag)).andExpect(jsonPath("$.total").value(0));
        mvc.perform(get(PUBLIC + "?lang=hi&category=lucknow&limit=24")).andExpect(jsonPath("$.items[*].slug", hasItem(slug + "-hi")));
        mvc.perform(get("/api/v1/public/article-categories")).andExpect(jsonPath("$[?(@.category=='lucknow')].hi").isNotEmpty());

        // saving without a change keeps the date; changing the text moves only "updated"
        save(DIR, id, body(slug, "lucknow", extra, hi)).andExpect(status().isOk());
        String same = mvc.perform(get(PUBLIC + "/" + slug + "?lang=en")).andReturn().getResponse().getContentAsString();
        assertEquals((String) JsonPath.read(same, "$.article.publishedAt"), JsonPath.read(same, "$.article.updatedAt"));
        save(DIR, id, body(slug, "lucknow", extra, null)).andExpect(status().isOk());
        String changed = mvc.perform(get(PUBLIC + "/" + slug + "?lang=en")).andReturn().getResponse().getContentAsString();
        assertEquals((String) JsonPath.read(first, "$.article.publishedAt"), JsonPath.read(changed, "$.article.publishedAt"));
        org.junit.jupiter.api.Assertions.assertNotEquals((String) JsonPath.read(changed, "$.article.publishedAt"), JsonPath.read(changed, "$.article.updatedAt"));
        // the removed Hindi page still leads to the article
        mvc.perform(get(PUBLIC + "/slugs/" + slug + "-hi")).andExpect(jsonPath("$.en").value(slug));
    }

    @Test
    void changedSlugKeepsTheOldAddressAndCannotBeReused() throws Exception {
        String old = slug(), now = slug();
        String id = create(DIR, body(old, "commercial", "", null));
        move(DIR, id, PUBLISH).andExpect(status().isOk());
        save(DIR, id, body(now, "commercial", "", null)).andExpect(status().isOk());
        mvc.perform(get(PUBLIC + "/" + old + "?lang=en")).andExpect(status().isNotFound());
        mvc.perform(get(PUBLIC + "/slugs/" + old)).andExpect(jsonPath("$.en").value(now));
        mvc.perform(post(STAFF).with(DIR).contentType(MediaType.APPLICATION_JSON).content(body(old, "news", "", null)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("slug_taken"));
        save(DIR, id, body(old, "commercial", "", null)).andExpect(status().isOk());   // its own old address can be taken back
        mvc.perform(get(PUBLIC + "/slugs/" + now)).andExpect(jsonPath("$.en").value(old));
        move(DIR, id, "{\"status\":\"archived\"}").andExpect(status().isOk());
        mvc.perform(get(PUBLIC + "/slugs/" + now)).andExpect(status().isNotFound());   // an archived article leaks nothing
    }

    @Test
    void validationAndEarlierCategories() throws Exception {
        for (String bad : new String[]{body(slug(), "guide", "", null), body("Bad Slug", "news", "", null),
                body(slug(), "news", ",\"canonicalUrl\":\"javascript:alert(1)\"", null),
                body(slug(), "news", ",\"tags\":[\"1\",\"2\",\"3\",\"4\",\"5\",\"6\",\"7\",\"8\",\"9\",\"10\",\"11\"]", null)}) {
            mvc.perform(post(STAFF).with(DIR).contentType(MediaType.APPLICATION_JSON).content(bad)).andExpect(status().isUnprocessableEntity());
        }
        mvc.perform(post(STAFF).with(bearer(EMPLOYEE_1)).contentType(MediaType.APPLICATION_JSON).content(body(slug(), "news", "", null))).andExpect(status().isForbidden());
        // an article from before the blog keeps its category and can still be edited
        String slug = slug(), id = create(DIR, body(slug, "news", "", null));
        jdbc.sql("UPDATE articles SET category = 'guide' WHERE id = cast(:id AS uuid)").param("id", id).update();
        save(DIR, id, body(slug, "guide", "", null)).andExpect(status().isOk()).andExpect(jsonPath("$.category").value("guide"));
        // an unapproved image cannot go live with an article
        UUID media = jdbc.sql("INSERT INTO site_media (storage_key, kind) VALUES ('test/' || gen_random_uuid(), 'editorial') RETURNING id").query(UUID.class).single();
        String withCover = body(slug, "news", "", null).replaceFirst("\\{", "{\"coverMediaId\":\"" + media + "\",");
        save(DIR, id, withCover).andExpect(status().isOk());
        move(DIR, id, PUBLISH).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("image_not_approved"));
        mvc.perform(get(PUBLIC + "?lang=en&limit=24")).andExpect(jsonPath("$.items[*].slug", not(hasItem(slug))));
    }
}
