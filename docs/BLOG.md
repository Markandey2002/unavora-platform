# Blog

## Pages
| Address | Content |
|---|---|
| `/en/blog`, `/hi/blog` | All articles, 12 per page (`?page=2`), search (`?q=`), tag (`?tag=`) and type (`?kind=video`) |
| `/{lang}/blog/category/{category}` | `real-estate-news`, `property-investment`, `noida`, `lucknow`, `prayagraj`, `home-buying-guides`, `commercial-property` |
| `/{lang}/blog/{slug}` | One article |
| `/{lang}/insights…` | Permanent redirect to the blog |

The menu shows "Blog", and a category is listed, once it has a published article in that language.

## Writing and publishing (CRM → Website content → Blog)
1. **Write.** English is required and Hindi is optional. The slug, SEO title, meta description, tags and image alt text are set per language. Upload and approve the featured image in the image library first.
2. **Submit for review.** Content managers submit; changing a submitted article returns it to draft.
3. **Publish or schedule.** Only staff with the publishing permission can do this, and they must confirm that they checked the facts. Their name and the time are recorded. Schedule times are India time.
4. **Move to draft or archive** removes the article from the website, the sitemap and search.

Rules for content: no property facts, market statistics, prices or investment claims without a source. Text drafted with AI is a draft like any other: a person must read it, check it and publish it.

Text format: blank line = paragraph, `## ` heading, `### ` smaller heading, `- ` list, `1. ` numbered list, `> ` quotation, `**bold**`, `[text](/properties)` or `[text](https://…)`. HTML is shown as text, never run.

## Status rules
`draft → in_review → scheduled | published → archived`. The public sees `published`, and `scheduled` once its time has passed. This is decided on every read, so no background job is involved; caches follow within about two minutes.

## SEO rules
- Search, tag and type results, and listings without articles, are `noindex`. Pages 2 and up have their own canonical address.
- hreflang and the sitemap name only existing translations; `x-default` is English.
- Changing the slug of an article that has been public keeps the old address as a permanent redirect.
- Fill in "Canonical URL" only for an article first published on another website; it is then left out of the sitemap.
- "Updated" changes only when the text changes after publication.
- Structured data: Article (or VideoObject) with BreadcrumbList.
- Search engines may crawl the site only at https://uainfrarealestate.com; test addresses are always blocked.

## Database (V23, additive)
`articles`: more categories, statuses `in_review` and `scheduled`, `reviewed_by`, `reviewed_at`, `content_updated_at`.
`article_translations`: `seo_title`, `meta_description`, `canonical_url`, `cover_alt`, `tags`.
`article_slug_redirects`: earlier slugs. Existing rows are not changed; categories from before the blog stay valid for the articles that use them.
