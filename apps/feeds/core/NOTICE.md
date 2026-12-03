<!-- SPDX-License-Identifier: AGPL-3.0-only -->
# Notices and licences: Feeds core

The `:core` module (feed reading, OPML, discovery, sanitizing and Webpage Text) is part of Feeds and licensed under
AGPL-3.0-only, except for the third-party work named below.

## readability.js (Mozilla Readability)

`src/main/kotlin/com/bookedos/feeds/core/extract/Readability.kt` is a Kotlin port, on jsoup, of readability.js
(https://github.com/mozilla/readability), the algorithm behind Firefox Reader View.

Copyright (c) 2010 Arc90 Inc, and Mozilla contributors. Licensed under the Apache License, Version 2.0
(http://www.apache.org/licenses/LICENSE-2.0). readability.js is itself based on Arc90's readability.js 1.7.1.

The port follows the upstream algorithm (unlikely-candidate removal, paragraph scoring with parent and grandparent
shares, link density, top candidate and sibling joining, the retry loop with its three flags, byline, title and
metadata detection, lazy images, conditional cleaning). The changes Feeds made are marked "Feeds:" in the file and
are licensed under AGPL-3.0-only as part of Feeds; the file carries
`SPDX-License-Identifier: AGPL-3.0-only AND Apache-2.0`. The Apache License 2.0 text must ship with the app
(for example in `assets/licenses/LICENSE-Apache-2.0.txt`, as Reader does).

## jsoup

jsoup 1.18.1 (https://jsoup.org), the HTML and XML parser under this module. MIT License:

```
The MIT License

Copyright (c) 2009-2024 Jonathan Hedley <https://jsoup.org/>

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

## Test pages

The pages in `src/test/resources/pages/` were written for these tests. Their markup imitates common kinds of sites
(WordPress, Substack, Ghost, Blogger, news, documentation, forum, AMP and others); all of their text is invented.
