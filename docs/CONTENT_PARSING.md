# Content Parsing & Normalization

Narra ingests content from multiple sources (RSS, EPUB, Web Articles) and normalizes them into a unified format for both the UI and the TTS engine.

## Content Representation: `ContentBlock`

Instead of handling raw HTML strings throughout the app, Narra parses content into a list of `ContentBlock` objects. This allows the UI to render different types of content (text, images, headings) appropriately and enables the TTS engine to handle them distinctly.

`ContentBlock` lives in the `domain` layer (`domain.models.ContentBlock`) and is Compose-free. Styled text is represented by `RichText` (plain `text` plus a list of `RichTextSpan` carrying bold/italic/link/footnote metadata), so parsing does not depend on the UI toolkit.

- **`ContentBlock.Paragraph`**: Contains a `RichText` for a standard paragraph of text.
- **`ContentBlock.BlockQuote`**: Represents quoted text blocks. A `<blockquote>` that holds only text
  and inline markup becomes a single block of this type; one that wraps block elements (`<p>`,
  lists, images, …) is descended into so its children keep their own types.
- **`ContentBlock.Heading`**: Represents structural headers with a specific level (e.g., H1, H2).
- **`ContentBlock.Image`**: Contains image metadata (URL, alt text).
- **`ContentBlock.Table`**: Represents tabular content as rows of cells with a header flag.
- **`ContentBlock.HorizontalRule`**: Represents a thematic break between sections.

## The Parsing Engine: `HtmlParser`

The `HtmlParser` (an object located in `data.parsing.HtmlParser`) is responsible for converting raw HTML from any source into `ContentBlock`s.

1. **JSoup Processing**: It uses JSoup to parse the HTML fragment.
2. **Recursive Traversal**: It traverses the DOM tree, mapping tags like `<b>`, `<i>`, and `<a>` to `RichTextSpan`s.
3. **Block Segmentation**: It identifies block-level elements (like `<p>`, `<div>`, `<h1>`) to create distinct blocks for the TTS queue.
4. **List Markers**: A `<li>` marker (`•` or `N.`) is prefixed to the item's first text block, even when the item wraps its content in `<p>`/`<div>` and even when pretty-printed HTML indents that block (the whitespace text node between `<li>` and its `<p>` is not content and must not consume the marker). It is never emitted as its own block: a bare `2.` would be shown as a stray line and spoken as a one-word sentence, and a marker left on an item that only holds media is dropped.

## Source Normalization

All sources are eventually mapped to the `Article` domain model, which tracks the source type, progress, and metadata.

### RSS Feeds
- **Logic**: Fetches feed XML and extracts full content from `<content:encoded>` or `<description>`.
- **Normalization**: Maps feed entries to `Article` entities, preserving the source feed's metadata.

### EPUB Files
- **Logic**: Uses a JVM EPUB library to extract the spine and manifest.
- **Normalization**: Each spine item in an EPUB becomes a separate `Article` (chapter), linked to the parent book via the shared source title.

### Web Articles
- **Logic**: Uses a **Readability** port to extract the "clean" article text from a URL.
- **Normalization**: Persists the source URL so the content can be refreshed.

## Preview Thumbnails

RSS/Atom items often carry their own image (`media:thumbnail`, `media:content`, an image
enclosure, or a first `<img>` in the description), and that image is used directly. Some feeds
publish only a title and link, so the item would otherwise show the feed's generic image until the
article is enqueued and its content is fetched.

To fill that gap, feed refresh looks at inbox items that have no image of their own and have not
been checked before, and reads the article page's prefix (at most 512 KB, `response.peekBody`) for
metadata. `ArticleMetadataExtractor` in `data/parsing` resolves it in the same order as the full
web-article fetch:

1. JSON-LD `image` / `thumbnailUrl` (plain string, array, or `ImageObject` with `url`/`contentUrl`).
2. `og:image:secure_url`, `og:image`, `twitter:image`, `og:image:url`.
3. `link[rel=image_src]`.

Relative values are resolved against the page URL, and only public URLs are kept. Found images are
downloaded and downscaled by `ImageDataSource` exactly like feed-provided ones.

The lookup is deliberately bounded:

- It runs during the normal refresh, sharing the refresh's network policy (including the WiFi-only
  setting).
- At most five pages are fetched per refresh, two at a time; items that miss the budget are picked
  up by a later refresh.
- `ArticleEntity.imageLookupAttempted` records a page that was reached (with or without an image) so a
  feed that never publishes one is not scraped on every refresh. A transient failure is not
  recorded and is retried later.
- Non-public links are never requested, mirroring the SSRF guard used for article downloads.

## UI Integration: `RichText.toAnnotatedString`

For the Reader UI, Narra maps the domain `RichText` to a Compose `AnnotatedString` (`ui.utils.RichTextUi.kt`). This ensures that links are clickable and styles (bold, italic) are preserved while the TTS is speaking.

## Best Practices
- **Speakable Text**: Use the `.toSpeakableText()` extension (`playback.RichTextSpeakable.kt`) to strip remaining UI-specific artifacts before sending content to the TTS engine. It replaces footnotes with spaces and shortens URL-like link text and plain-text URLs to `link to <host>`, returning a character map plus whole-span replacement ranges so highlighting still points at the reader's text. Email addresses are exempt from shortening so they are read as an address (`admin at example dot com`) rather than `link to example.com`. Highlighting must map ranges with `SpeakableText.mapTtsRangeToOriginal`, which expands any word spoken from a shortened URL to the entire original URL instead of a slice of it.
- **Background Parsing**: Heavy parsing (especially for large EPUBs) should always be performed off the main thread.
