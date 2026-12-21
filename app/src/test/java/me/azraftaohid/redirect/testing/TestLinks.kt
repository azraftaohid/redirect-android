package me.azraftaohid.redirect.testing

import me.azraftaohid.redirect.domain.model.LinkRecord

/** A link as the server returns it, for screen and component tests. */
fun sampleLink(
  slug: String = "imported-xxal",
  tags: List<String> = listOf("docs"),
  isActive: Boolean = true,
  expiresAt: String? = null,
): LinkRecord = LinkRecord(
  id = "id-$slug",
  slug = slug,
  targetUrl = "https://example.com/some/very/long/destination/path",
  title = "Imported Link",
  statusCode = 307,
  tags = tags,
  isActive = isActive,
  forwardQuery = true,
  clickCount = 12,
  expiresAt = expiresAt,
  createdAt = "2026-01-01T00:00:00.000Z",
  updatedAt = "2026-01-01T00:00:00.000Z",
)

/** The JSON of [sampleLink], for [FakeHttp] replies. */
fun sampleLinkJson(slug: String, tags: List<String> = listOf("docs"), lastClickedAt: String? = null): String =
  """{"id":"id-$slug","slug":"$slug","targetUrl":"https://example.com/$slug","title":"Link $slug",""" +
    """"statusCode":307,"tags":[${tags.joinToString(",") { "\"$it\"" }}],"isActive":true,"forwardQuery":true,""" +
    """"clickCount":3,"createdAt":"2026-01-01T00:00:00.000Z","updatedAt":"2026-01-01T00:00:00.000Z"""" +
    (lastClickedAt?.let { ""","lastClickedAt":"$it"""" } ?: "") + "}"
