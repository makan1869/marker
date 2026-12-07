# Marker sample document

This file exercises everything Marker can render. Open it with **File > Open...** or drop it on the window.
Jump within the document: [Links](#links), [Tables](#tables), [Code](#code) (in-page `#anchor` links use GitHub-style
heading slugs) &mdash; an unknown anchor such as [nowhere](#no-such-heading) simply does nothing.

<!-- HTML comments, like this one, are not shown. -->

## Inline formatting

Plain text with *emphasis*, **strong text**, ***both***, ~~strikethrough~~ and `inline code`.
A backslash-escaped \*asterisk\* and entities: &copy; 2026 &amp; beyond, &#x1F600; and &#128512;.
A footnote reference[^1] is shown as superscript text (the definition is an ordinary paragraph below).

[^1]: Footnotes are not linked.

A soft line break
continues the same paragraph.  
A hard line break (two trailing spaces) starts a new line.

## Headings

### Level three
#### Level four
##### Level five
###### Level six

Setext heading
==============

Another setext heading
----------------------

## Links

- Web: [Kotlin](https://kotlinlang.org "Kotlin home page") opens in the system browser.
- Autolink: <https://www.jetbrains.com> and a bare URL https://github.com
- Mail: <hello@example.com> and [write to us](mailto:hello@example.com)
- Reference style: [the markdown spec][spec] and [CommonMark].
- Another document (relative): [the other sample](other.md)
- Empty destination (shown as plain text): [no target]()
- Hover a link to see where it really goes in the status line at the bottom of the window.
- Blocked on purpose (shown as plain text, never opened): [click me](javascript:alert(1)) and [a file](file:///etc/passwd) and [custom](myapp://open)

[spec]: https://spec.commonmark.org/
[CommonMark]: https://commonmark.org/

## Images

Remote images are never fetched; the alt text is shown in a placeholder:

![A remote image](https://example.com/logo.png)

Local images are loaded from disk relative to this file:

![Local sample image](sample.png)

## Lists

- Unordered item
- Another item
  - Nested item
    - Deeper nesting
  - Back one level
- Last item

1. First
2. Second
   1. Nested ordered
   2. Still nested
3. Third

5. A list that starts at five
6. Six

### Task list

- [x] Render markdown
- [x] Watch the file for changes
- [ ] World domination

## Block quotes

> A quote with **formatting**,
> continued on a second line.
>
> > A nested quote.
>
> Back to the outer quote.

## Code

Fenced, with a language (monospace, scrolls horizontally, whitespace preserved):

```kotlin
fun main() {
    val veryLongLine = "This line is intentionally long so that the code block needs to scroll horizontally instead of wrapping around"
    println(veryLongLine)
}
```

Indented code block:

    plain indented code
      keeps   its   spacing

    and a blank line above

## Tables

| Left | Center | Right |
|:-----|:------:|------:|
| a    |   b    |     c |
| **bold** | `code` | [link](https://example.com) |
| escaped pipe | `a\|b` | a \| b |
| 1    |   2    |     3 |

## Horizontal rule

---

## Raw HTML is never rendered

<div onclick="alert('xss')"><script>alert('not executed')</script>This is shown as inert source text.</div>

An inline <b>tag</b> is also shown literally.
