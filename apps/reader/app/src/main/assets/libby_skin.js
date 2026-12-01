// SPDX-License-Identifier: AGPL-3.0-only
/*
 * BookedReader's skin over Libby's own web reader (LibbyReadActivity).
 *
 * Libby's reader opens and decodes the loan, as it is licensed to; this script never reads the book's content out,
 * never stores it, and never touches the reader's decoding. It only changes how the pages look and who turns them:
 *  - our typography: a stylesheet added to each chapter document inside Libby's own styling step, so Libby paginates
 *    after it, and Libby's text scale set to our size;
 *  - our margins: each chapter's margin rule answers with ours, so Libby's pages, frames and page turns all agree;
 *  - none of Libby's controls: its menus stay closed and its animations are off (the app owns every touch);
 *  - page turns, chapter jumps and the position come from Libby's own commands and compass;
 *  - bookmarks, highlights, notes and search are Libby's own (its marks manager, its search), so they stay with the
 *    loan in Libby and show wherever Libby opens it; Libby's own marks drawing is restyled to the reading screen's.
 * Book text returned to the app is only ever shown, never stored: the words being selected, a highlight's passage (as
 * Libby's own marks list shows it) and a search hit's surrounding words (as Libby's own search list shows them).
 */
(function () {
  if (window.__booked) return;
  var B = window.__booked = { applied: null };

  function ready() {
    return !!(window.BIF && BIF.state && BIF.state.ready && BIF.context && BIF.context.spine && BIF.objects &&
      BIF.objects.readabilityManager && BIF.objects.compass && BIF.objects.commands && BIF.objects.marksManager &&
      BIF.objects.searchManager && BIF.objects.pincer && BIF.objects.stencil);
  }
  B.ready = ready;

  function command(name) {
    var all = BIF.objects.commands.all || [];
    for (var i = 0; i < all.length; i++) if (all[i].attributes && all[i].attributes.name === name) return all[i].attributes.callback;
    return null;
  }

  function chapterCss(o) {
    var rules = [];
    // the reading screen's bundled fonts, which the app answers for at their address on this host
    if (o.faces) rules.push(o.faces);
    var text = 'body, p, div, li, td, th, blockquote';
    var decl = 'line-height: ' + o.lineHeight + ' !important;';
    if (o.font) decl += ' font-family: ' + o.font + ' !important;';
    if (o.align) decl += ' text-align: ' + o.align + ' !important;';
    if (o.bold) decl += ' font-weight: bold !important;';
    // hyphenation as the reading screen's (its Hyphenate setting, on by default): without it a justified line is spread
    // over wide gaps (2026-10-31, The Curious Incident); the web engine hyphenates a document that names its language
    if (o.hyphenate) decl += ' -webkit-hyphens: auto !important; hyphens: auto !important;';
    rules.push(text + ' { ' + decl + ' }');
    // as the reading screen's stylesheet: a plain rule, so a book's own classed paragraphs (scene breaks) keep theirs
    rules.push('p { margin-top: 0; margin-bottom: ' + o.paragraphSpacing + 'em; }');
    // the panel is monochrome: nothing may be lighter than the ink. Dark pages are the page's own colours flipped (black
    // paper, white ink, pictures as they are): a colour filter over the whole web view (2026-09-30, the
    // black page) made the web engine give up drawing spreads it drew unfiltered, at any size, 3 of 3 against 0 of 3
    var paper = o.dark ? '#000' : '#fff', ink = o.dark ? '#fff' : '#000';
    rules.push('html { background: ' + paper + ' !important; }');
    rules.push('body, p, span, div, a, li, h1, h2, h3, h4, h5, h6 { color: ' + ink + ' !important; background: transparent !important; }');
    rules.push('a { text-decoration: underline; }');
    // pictures keep their own tones in dark mode (2026-11-04): only the page and its ink are inverted
    rules.push('* { transition: none !important; animation: none !important; }');
    return rules.join('\n');
  }

  function bookLanguage() {
    try { var l = BIF.map.language || BIF.map['dc:language'] || (BIF.map.metadata && BIF.map.metadata.language); if (l && l.length) return String(l.join ? l[0] : l); } catch (e) {}
    return 'en';
  }

  function styleDocument(doc) {
    if (!doc || !doc.head || !B.applied) return;
    var s = doc.getElementById('booked-typo');
    if (!s) { s = doc.createElement('style'); s.id = 'booked-typo'; doc.head.appendChild(s); }
    // a chapter that does not name its language takes the book's, so hyphenation knows the words
    var de = doc.documentElement;
    if (de && !de.getAttribute('lang') && !de.getAttribute('xml:lang')) { var lang = bookLanguage(); if (lang) de.setAttribute('lang', lang); }
    s.textContent = B.applied.css;
    // "Publisher's styles" off: the book's own stylesheets step aside, Libby's pagination sheets stay
    var links = doc.querySelectorAll('link[rel~="stylesheet"]');
    for (var i = 0; i < links.length; i++) links[i].disabled = !B.applied.publisherStyles;
    var styles = doc.querySelectorAll('style');
    for (var j = 0; j < styles.length; j++) {
      var st = styles[j];
      if (st.id === 'booked-typo' || st.id === 'booked-fit' || /^_(LENS|SHEET)_/.test(st.id || '')) continue;
      st.disabled = !B.applied.publisherStyles;
    }
    // last, so the pictures are measured under the rules the page will be laid out with, and again once this chapter
    // is shown if Libby styled it in its hidden preload frame
    try { refitWhenShown(doc); } catch (e) {}
    try { fitFigures(doc); } catch (e) {}
  }

  function margins() { var m = B.applied.margins; return { t: m.t, b: m.b, x: m.x }; }

  // room left over the caption's own height, so a rounded picture height never spills the page
  var FIT_SLACK = 4;
  // more words than this under a picture are the page's text, not a caption
  var FIT_TEXT_MAX = 400;
  // a picture shrunk below this share of the page is not worth it: the caption belongs to the next page instead
  var FIT_LEAST = 0.4;
  // a character's width in its own type size, averaged over the mixed case of a caption: enough to count a caption's
  // lines where there is no layout to measure them in (the hidden preload frame below)
  var FIT_CHAR_WIDTH = 0.55;

  /** An element's height on the page, its own margins counted in. */
  function outerHeight(view, el) {
    var r = el.getBoundingClientRect(), cs = view.getComputedStyle(el);
    return r.height + (parseFloat(cs.marginTop) || 0) + (parseFloat(cs.marginBottom) || 0);
  }

  /**
   * The height of the page the picture is being fitted to. Libby preloads the neighbouring chapters in a frame of no
   * size, and that is where a chapter reached by turning pages is styled: the chapter document's own window measures
   * innerHeight and innerWidth 0 at that _applyToDocument call, and Libby often never applies to that document again
   * once the chapter is shown (2026-11-11, Life of Pi chapter 90 read into by turning pages forward: every caption
   * there was pushed to the next page, while the same chapter opened straight from the contents was right). So the
   * column height is asked of Libby's own pagination sheet first, which writes it on the chapter's html even in the
   * hidden frame (650 px); then of this window, which the reading frame fills (714 px on this unit, less our margins);
   * then of the chapter's own window. Only when none of the three answers is a height does the fit give up.
   */
  function pageRoom(doc, view, m) {
    try {
      var column = parseFloat(view.getComputedStyle(doc.documentElement).height);
      if (column > 0) return column;
    } catch (e) {}
    var top = window.innerHeight - m.t - m.b;
    if (top > 0) return top;
    var own = view.innerHeight - m.t - m.b;
    return own > 0 ? own : 0;
  }

  /**
   * A caption's height on the page: measured where there is a layout to measure, counted from the computed styles
   * where there is none (the hidden preload frame above, where every rect comes back 0). Counting needs no layout: the
   * caption's characters over the column's width give its lines, the lines over its line height give its box. A
   * caption's words are only counted here, never read out, kept nor handed anywhere (the file's rule above).
   */
  function captionHeight(doc, view, el, m) {
    if (view.innerWidth > 0) { var measured = outerHeight(view, el); if (measured > 0) return measured; }
    var cs = view.getComputedStyle(el), font = parseFloat(cs.fontSize) || 0;
    var line = parseFloat(cs.lineHeight);
    if (!(line > 0)) line = font * 1.2; // line-height: normal
    var column = parseFloat(view.getComputedStyle(doc.documentElement).columnWidth);
    if (!(column > 0)) column = window.innerWidth - 2 * m.x;
    if (!(font > 0) || !(line > 0) || !(column > 0)) return 0;
    var chars = (el.textContent || '').replace(/\s+/g, ' ').trim().length;
    var lines = Math.max(1, Math.ceil(chars * FIT_CHAR_WIDTH * font / column));
    return lines * line + (parseFloat(cs.marginTop) || 0) + (parseFloat(cs.marginBottom) || 0) +
      (parseFloat(cs.paddingTop) || 0) + (parseFloat(cs.paddingBottom) || 0);
  }

  /**
   * One more fit, in the chapter's next frame: the events that ask for it (the preload frame getting its size, a
   * picture arriving late) come in bursts, and one fit answers the whole burst. A fit writes only a stylesheet and
   * attributes inside the chapter document, never a size on any window, so a fit cannot bring about the resize that
   * would call it again.
   */
  function soonFit(doc) {
    var view = doc.defaultView;
    if (!view || view.__bookedFitSoon) return;
    view.__bookedFitSoon = true;
    var run = function () { view.__bookedFitSoon = false; try { fitFigures(doc); } catch (e) {} };
    if (typeof view.requestAnimationFrame === 'function') view.requestAnimationFrame(run); else setTimeout(run, 0);
  }

  /**
   * A chapter first styled in the hidden preload frame is fitted again for real once it is shown: the frame getting its
   * size fires 'resize' on the chapter's own window (2026-11-11, Life of Pi chapter 90). One listener per chapter
   * window, kept by a flag on the window itself, since styleDocument runs again on every typography change.
   */
  function refitWhenShown(doc) {
    var view = doc.defaultView;
    if (!view || !view.addEventListener || view.__bookedRefit) return;
    view.__bookedRefit = true;
    view.addEventListener('resize', function () { if (view.innerWidth > 0) soonFit(doc); });
  }

  /**
   * A picture's caption elements: the ones inside its container (a figure, or whatever block holds the picture and the
   * words), else the single element after a container that holds no words of its own. after: the caption stands outside
   * the container. box: the thing a page break must not come after, which is the container when the caption is outside
   * it and whatever holds the picture inside the container when the caption is in there with it.
   */
  function captionsOf(container, img) {
    var out = [], kids = container.children || [], holder = null, i;
    if ((container.textContent || '').trim()) {
      for (i = 0; i < kids.length; i++) {
        var k = kids[i];
        if (k === img || (k.contains && k.contains(img))) { holder = k; continue; }
        if ((k.textContent || '').trim()) out.push(k);
      }
      return { list: out, after: false, box: holder };
    }
    // the other shape books use: <div class="image"><img></div><p class="caption">...</p>
    var sib = container.nextElementSibling, cls = sib ? (sib.getAttribute('class') || '') : '';
    if (sib && (sib.tagName === 'FIGCAPTION' || /capt|legend/i.test(cls)) && (sib.textContent || '').trim()) return { list: [sib], after: true, box: container };
    return { list: [], after: false, box: null };
  }

  /**
   * A picture's caption under the picture, on the picture's own page (2026-11-11: "the description of the image
   * stays placed under the image as they are supposed to be"). Libby sizes every picture to the whole column (the inline
   * style it writes on each layout: max-height: <column>px; height: 100%), so a captioned picture fills its page and
   * leaves the caption for the next one. Here the picture gets the column less its caption, keeping its proportions.
   * The size is a rule of ours keyed by an attribute on the picture, not an inline style: Libby writes its own inline
   * style again after every layout, and an inline size would not last a single reflow. A caption's words are measured
   * and counted here, never kept nor handed anywhere (the file's rule above).
   */
  function fitFigures(doc) {
    var view = doc.defaultView;
    if (!view || !doc.body) return;
    var m = margins(), pageHeight = pageRoom(doc, view, m);
    var sheet = doc.getElementById('booked-fit');
    if (!sheet) { sheet = doc.createElement('style'); sheet.id = 'booked-fit'; doc.head.appendChild(sheet); }
    // the last run's marks and rules go first, so every picture is measured at the size Libby gives it
    var marked = doc.querySelectorAll('[data-booked-fit], [data-booked-keep]');
    for (var i = 0; i < marked.length; i++) { marked[i].removeAttribute('data-booked-fit'); marked[i].removeAttribute('data-booked-keep'); }
    sheet.textContent = '';
    if (!(pageHeight > 0)) return;
    var imgs = doc.body.querySelectorAll('img'), rooms = [], seen = {}, keep = false;
    for (var k = 0; k < imgs.length; k++) {
      var img = imgs[k], container = (img.closest && img.closest('figure')) || img.parentElement;
      if (!container) continue;
      var cap = captionsOf(container, img);
      if (!cap.list.length) continue;
      // a picture inside an ordinary paragraph is not a figure: those words are the page's text
      var words = (cap.after ? cap.list[0].textContent : container.textContent) || '';
      if (words.replace(/\s+/g, ' ').trim().length > FIT_TEXT_MAX) continue;
      var capH = 0;
      for (var c = 0; c < cap.list.length; c++) capH += captionHeight(doc, view, cap.list[c], m);
      // a picture that arrives after this run is fitted again when it lands, once per picture
      if (!img.__bookedFitLoad && img.addEventListener) {
        img.__bookedFitLoad = true;
        img.addEventListener('load', function () { soonFit(doc); });
      }
      // the picture and its caption are kept together whatever the two measure: a small picture needs no resizing and
      // is parted from its caption just as easily, by a page break falling between them (a figure breaks like any
      // other block). Only that one break is forbidden, not every break in the figure; and a break rule counts for
      // nothing on an inline box, so an inline picture among a paragraph's words is untouched by this as well
      if (cap.box && cap.box !== doc.body) {
        cap.box.setAttribute('data-booked-keep', 'after');
        for (var p = 0; p < cap.list.length; p++) cap.list[p].setAttribute('data-booked-keep', 'before');
        keep = true;
      }
      var room = Math.floor(pageHeight - capH - FIT_SLACK);
      if (room < pageHeight * FIT_LEAST) continue;
      // a picture not laid out yet is taken to be as tall as Libby will make it (the whole column)
      var tall = img.getBoundingClientRect().height;
      if (!(tall > 0)) tall = pageHeight;
      if (tall + capH <= pageHeight) continue;
      img.setAttribute('data-booked-fit', String(room));
      if (!seen[room]) { seen[room] = true; rooms.push(room); }
    }
    var rules = [];
    for (var r = 0; r < rooms.length; r++) {
      rules.push('img[data-booked-fit="' + rooms[r] + '"] { max-height: ' + rooms[r] + 'px !important; height: auto !important;' +
        ' width: auto !important; max-width: 100% !important; }');
    }
    if (keep) {
      rules.push('[data-booked-keep="after"] { break-after: avoid !important; }');
      rules.push('[data-booked-keep="before"] { break-before: avoid !important; }');
    }
    sheet.textContent = rules.join('\n');
  }

  /**
   * Libby measures a chapter's width as ceil(scrollWidth / page) pages, re-measuring with the chapter's last width already
   * applied to its frame; in this WebView an element's scrollWidth is never less than its frame, so a chapter can only
   * ever grow. One first measured under Libby's own type (before apply) then kept a page it no longer needed: a blank
   * page before the next chapter (2026-10-20, Life of Pi chapter 66: 14 pages applied, 13 of text). Libby's own answer for
   * such browsers is the profile quirk below (the frame is measured at width 0): switched on here for every re-measure.
   */
  function honestWidths() {
    try {
      var pr = BIF.context.profile;
      if (pr.__booked) return;
      var q = pr.quirks;
      pr.quirks = function (n) { return n === 'iframe-scrollwidth-expands-to-width' ? true : q.apply(this, arguments); };
      pr.__booked = true;
    } catch (e) {}
  }

  function hook() {
    honestWidths();
    var rm = BIF.objects.readabilityManager;
    if (!rm.__booked) {
      var original = rm._applyToDocument;
      rm._applyToDocument = function (doc) {
        var r = original.apply(this, arguments);
        try { styleDocument(doc); } catch (e) {}
        return r;
      };
      rm.__booked = true;
    }
    var comps = BIF.context.spine._.components || [];
    for (var i = 0; i < comps.length; i++) comps[i]._reflowableMargins = margins;
    try { require('lens/src/component-columned')._reflowableMargins = margins; } catch (e) {}
  }

  function topStyle() {
    var s = document.getElementById('booked-top');
    if (!s) { s = document.createElement('style'); s.id = 'booked-top'; document.head.appendChild(s); }
    var paper = B.dark ? '#000' : '#fff', ink = B.dark ? '#fff' : '#000';
    s.textContent = 'html, body, .book-surface { background: ' + paper + ' !important; }\n' +
      '* { transition: none !important; animation: none !important; }\n' +
      '.shibui-halos, .book-widgets { display: none !important; }\n' +
      // Libby's marks, drawn as the reading screen draws them: a highlight is a thick underline (a grey fill goes
      // patchy in the panel's fast waveform), a search hit an outline; the selection is drawn by the app, over the page
      '.stencil > .mask-highlight { background: transparent !important; opacity: 1 !important; mix-blend-mode: normal !important;' +
      ' box-shadow: none !important; border: 0 !important; border-bottom: 2px solid ' + ink + ' !important; box-sizing: border-box !important; }\n' +
      '.stencil > .mask-search-result { background: transparent !important; opacity: 1 !important; mix-blend-mode: normal !important;' +
      ' box-shadow: none !important; border: 0 !important; outline: 1.5px solid ' + ink + ' !important; outline-offset: 1px !important; }\n' +
      '.stencil > .mask-pincer-chunk { display: none !important; }';
  }

  /**
   * Libby's own dialogs for marks and search never open over the page: this window has its own. Nor does its overview of
   * the book (cover, time spent reading, blurb), which it opens by itself at the end of the book and which the panel drew
   * see-through over the page, staying while the pages turned under it (2026-10-31, the owner's photo at chapter 90).
   */
  function guard() {
    if (B.guarded) return;
    B.guarded = true;
    BIF.events.on('bifocal:command:execute', function (e) {
      if (e.m && /^(marks|mark-edit|search|dictionary|overview)$/.test(e.m.name)) e.preventDefault();
    }, true);
    // a search outline drawn after the search was closed (its chapter was still loading) is taken away again
    BIF.events.on('bifocal:search:jumped', function () { if (!B.found_) try { BIF.objects.stencil.remove('search-result'); } catch (e) {} });
    offers();
  }

  /**
   * Libby's reader puts its questions in a notifier inside .book-widgets, which the skin hides (and no touch could reach
   * it anyway), so the two that matter are handed to the app to ask (see where()):
   *  - its place on another device is further along: "go there or stay?" (Libby asks this when the book opens and when
   *    it is pulled again); if Libby asked before this took over, the question is closed and asked again;
   *  - a chapter could not be fetched: "try again".
   */
  function offers() {
    var ps = BIF.objects.possession;
    if (ps && !ps.__booked) {
      ps.__booked = true;
      ps._syncPrompt = function (local, remote) {
        try {
          // the page the app names is the place Libby would go to
          var place = this._placeHashToPlace(remote), pct = place && place.percentageOfBook;
          B.offer = { place: place, percent: typeof pct === 'number' && isFinite(pct) ? pct : (remote.percentageOfBook || 0), chapter: remote.chapterTitle || '', stamp: remote.timestamp || 0 };
        } catch (e) {}
      };
      var n = BIF.objects.notifier;
      if (n && n._ && n._.lockOpen) { try { BIF.events.dispatch('bifocal:notify:close'); ps.sync(); } catch (e) {} }
    }
    BIF.events.on('bifocal:notify:dialog', function (e) {
      var m = e.m || {};
      if (m.headingText !== 'reader.reload') return;
      BIF.events.stop(e);
      B.trouble = (m.actions && m.actions.ok && m.actions.ok.onTap) || null;
    }, true);
  }

  /** A chapter Libby could not fetch: its own "try again". */
  B.retry = function () { var f = B.trouble; B.trouble = null; try { if (f) f(); return !!f; } catch (e) { return false; } };

  /** The other device's place: taken (Libby's own "go there"), or declined. */
  B.takeOffer = function () { var o = B.offer; B.offer = null; if (!o) return false; try { return !!o.place.seek(); } catch (e) { return false; } };
  B.dropOffer = function () { B.offer = null; return true; };

  /** Asks Libby for this loan's marks and place from its other devices, as its own reader does on coming back to it. */
  B.pull = function () { try { BIF.objects.possession.sync(); return true; } catch (e) { return false; } };

  /**
   * The size Libby's text scale multiplies: its text scaler sizes each chapter so its most common text is
   * textScale x this (18 px on a screen this small), whatever the chapter's own styles. Measuring a page instead was
   * fooled by whatever was showing: opened on its title page, Life of Pi came out half as large again (2026-09-23).
   */
  function baseFontPx() {
    var rm = BIF.objects.readabilityManager;
    try { var c = rm._scaleCorrection(); if (c > 0) return c; } catch (e) {}
    var scale = rm.textScale || 1;
    var frames = document.querySelectorAll('iframe');
    for (var i = 0; i < frames.length; i++) {
      try {
        var d = frames[i].contentDocument, px = parseFloat(d.defaultView.getComputedStyle(d.documentElement).fontSize);
        if (px > 0) return px / scale;
      } catch (e) {}
    }
    return 18;
  }

  /**
   * One page across the screen whichever way it is turned, as the reading screen's own pages are (2026-10-02:
   * "when rotated in landscape it makes two ugly pages side by side. Needs to look like how local books do when in
   * landscape"). Libby's reader puts two narrow pages side by side on a wide screen unless its page-spread setting says
   * one; the setting is set through Libby's own layout manager, which keeps it for the next opening too.
   */
  function onePage() {
    try {
      var lm = BIF.objects.layoutManager;
      if (lm && typeof lm.spread === 'function' && BIF.state.spread !== 1) { lm.spread(false); return true; }
    } catch (e) {}
    return false;
  }
  B.onePage = onePage;

  /** Our typography and margins, then one reflow by Libby. o: fontPx, font, bold, lineHeight, paragraphSpacing,
   *  align, hyphenate, publisherStyles, margins {t, b, x} (CSS px). */
  B.apply = function (o) {
    if (!ready()) return false;
    onePage();
    var base = baseFontPx();
    B.dark = !!o.dark; B.options = o;
    B.applied = { css: chapterCss(o), publisherStyles: o.publisherStyles, margins: o.margins };
    topStyle();
    guard();
    hook();
    var rm = BIF.objects.readabilityManager;
    // the same scale twice is no change to Libby, and no reflow: nudge it by a hair so the new rules are measured
    var scale = Math.round(o.fontPx / base * 10000) / 10000;
    if (Math.abs((rm.textScale || 1) - scale) < 0.00005) scale += 0.0001;
    rm.textScale = scale;
    rm.commit();
    B.reading();
    return true;
  };

  /** The palette alone, onto the page as it stands: no reflow (colours move nothing). Before apply, nothing to do. */
  B.palette = function (dark) {
    if (!B.options) return false;
    B.options.dark = !!dark; B.dark = !!dark;
    B.applied.css = chapterCss(B.options);
    topStyle();
    var frames = document.querySelectorAll('iframe');
    for (var i = 0; i < frames.length; i++) { try { styleDocument(frames[i].contentDocument); } catch (e) {} }
    return true;
  };

  /** Libby's menus closed: the page alone. */
  B.reading = function () {
    try { var mm = BIF.objects.modeManager; if (BIF.state.mode !== 'reading') { mm.exitMode(BIF.state.mode); if (BIF.state.mode !== 'reading') mm.exitModes(); } } catch (e) {}
    return BIF.state.mode;
  };

  /**
   * Page turns, one after another: each waits until Libby's page has moved from where the last one left it (or a short
   * while, at either end of the book), so a quick second press is never lost inside Libby while it is still turning.
   * A held key's repeat is taken only when no turn is waiting, so the pages stop soon after the key is let go.
   */
  var turns = [], turning = false, TURN_STEP_MS = 20, TURN_WAIT_MS = 600;

  function placeKey() {
    try { var p = BIF.objects.compass.place.toHash(); return p.spinePosition + ':' + p.percentageOfComponent + ':' + p.percentageOfBook; } catch (e) { return ''; }
  }

  function nextTurn() {
    if (turning || !turns.length) return;
    var f = command(turns.shift() > 0 ? 'page-forward' : 'page-backward');
    if (!f) { turns = []; return; }
    var was = placeKey(), waited = 0;
    turning = true;
    try { f(); } catch (e) {}
    (function wait() {
      if (waited > 0 && (placeKey() !== was || waited >= TURN_WAIT_MS)) { turning = false; nextTurn(); return; }
      waited += TURN_STEP_MS;
      setTimeout(wait, TURN_STEP_MS);
    })();
  }

  /** A page turn, forward for dir > 0: true when it will be made (in its turn), false when not. */
  B.turn = function (dir, held) {
    if (!command(dir > 0 ? 'page-forward' : 'page-backward')) return false;
    if (held && turns.length) return false;
    turns.push(dir);
    nextTurn();
    return true;
  };
  B.chapter = function (dir) { var f = command(dir > 0 ? 'chapter-forward' : 'chapter-backward'); if (f) f(); return !!f; };
  B.seek = function (target) { try { return BIF.objects.compass.seek(target); } catch (e) { return false; } };
  /**
   * Opens the page at a share of the book (0..1): Go to page and Jump to furthest read (2026-10-25, the reading screen's
   * rows on a Libby book too). Libby's compass takes several shapes of target; the ones it has are tried in turn and the
   * one that took is named (the log, for the device check).
   */
  B.seekPercent = function (pct) {
    var c = BIF.objects.compass, tries = [];
    pct = Math.max(0, Math.min(1, pct));
    function go(name, f) { try { var r = f(); tries.push(name + ':' + (r === undefined ? 'void' : !!r)); if (r !== false) return true; } catch (e) { tries.push(name + ':err'); } return false; }
    var spine = BIF.map.spine || [], total = 0, bytes = [];
    for (var i = 0; i < spine.length; i++) { bytes.push(spine[i]['-odread-file-bytes'] || 0); total += bytes[i]; }
    var want = pct * total, acc = 0, pos = 0, inC = 0;
    for (var j = 0; j < bytes.length; j++) { if (acc + bytes[j] >= want || j === bytes.length - 1) { pos = j; inC = bytes[j] > 0 ? (want - acc) / bytes[j] : 0; break; } acc += bytes[j]; }
    // by the files' sizes first, as where() counts the place (Libby's own share moves as it lays chapters out)
    // (Libby's seek takes a number as the file's index plus the share of it; an object needs its component)
    var sp = spine.length && spine[pos]['-odread-spine-position'] !== undefined ? spine[pos]['-odread-spine-position'] : pos;
    if (total > 0 && go('floc', function () { return c.seek(pos + Math.max(0, Math.min(0.999, inC))); })) return tries.join(' ');
    if (total > 0 && go('component', function () { var comp = BIF.context.spine.byPosition(sp); return comp ? c.seek({ component: comp, percentageOfComponent: Math.max(0, Math.min(1, inC)) }) : false; })) return tries.join(' ');
    if (go('percentageOfBook', function () { return c.seek({ percentageOfBook: pct }); })) return tries.join(' ');
    return 'none ' + tries.join(' ');
  };

  /**
   * Bytes of a book's chapter files to a page, for a page count that does not change with the type size (see where()):
   * the reading screen's page is 1,600 characters of text (data/Pages.kt), and a chapter file carries about 0.8 of a
   * character of text per byte (measured 2026-09-23 on four chapters of Life of Pi: 0.68 to 0.93, 0.81 overall).
   */
  var BYTES_PER_PAGE = 2000;

  /** A file's index in Libby's list of the book's files, from its spine position (Libby's own lookup: the position, else the index). */
  function spineIndex(spine, pos) {
    for (var i = 0; i < spine.length; i++) { var n = spine[i]['-odread-spine-position']; if ((n === undefined ? i : n) == pos) return i; }
    return Math.max(0, Math.min(spine.length - 1, pos));
  }

  /**
   * Where the reader is: position in the book; the chapter (as the contents list has it) and how much of the book is left
   * in it; and page numbers that stay put when the type size changes, as the reading screen's do (its pages are the text
   * cut into fixed lengths, not screens). Sizes come from Libby's own list of the book's files.
   */
  B.where = function () {
    var place = BIF.objects.compass.place, p = place.toHash(), spine = BIF.map.spine || [], bytes = [], total = 0;
    for (var i = 0; i < spine.length; i++) { bytes.push(spine[i]['-odread-file-bytes'] || 0); total += bytes[i]; }
    // the place's own number (the file's index and the share of it) first: set as soon as Libby has the place, where the
    // hash's spine position can still be missing as a book opens (2026-10-31: "Page 1 of 233" at 7% until a turn)
    var floc = typeof place.floc === 'number' && isFinite(place.floc) && place.floc >= 0 ? place.floc : null;
    // the page on the screen first: as a book opens, Libby shows the page at its place a moment before its own record of
    // the place has it ("Page 1 of 233" and no chapter for 2.5 s, 2026-10-31)
    var seen = null;
    try { seen = shownPlace(spine); } catch (e) {}
    var stale = seen !== null && (floc === null || Math.floor(floc) !== Math.floor(seen));
    // settled: the page shown and Libby's record of the place agree (to within a page); as a book opens they differ
    // while Libby lays the chapter out again in our type, and every reading then is off (2026-11-01: "Chapter 2, Page 9")
    var near = Math.max(0.02, p.pageSizePercentage || 0) * 1.5;
    var settled = seen === null ? floc !== null : floc !== null && Math.abs(seen - floc) <= near;
    if (seen !== null) floc = seen;
    var cur = floc !== null ? Math.min(spine.length - 1, Math.floor(floc)) : spineIndex(spine, p.spinePosition || 0);
    var inC = floc !== null ? floc - Math.floor(floc) : p.percentageOfComponent || 0, before = 0;
    for (var b = 0; b < cur; b++) before += bytes[b];
    // the place by the files' sizes, which never change: Libby's own share of the book is its page count so far, and that
    // counts the chapters it has not laid out yet by a guess, so it moves as they are laid out (2026-10-31: page
    // 346 at the end of chapter 85, lower after the book was downloaded again, and 20 lower after a few pages back)
    var at = total > 0 ? Math.min(1, (before + (bytes[cur] || 0) * Math.max(0, Math.min(1, inC))) / total) : (p.percentageOfBook || 0);
    // the contents entries, by the file each starts in; this chapter runs to the next entry's file
    var starts = [];
    B.toc().forEach(function (e) {
      var path = (e.path || '').split('#')[0];
      for (var j = 0; j < spine.length; j++) if (spine[j].path === path) { starts.push(j); break; }
    });
    starts.sort(function (a, b) { return a - b; });
    var end = spine.length;
    for (var k = 0; k < starts.length; k++) if (starts[k] > cur) { end = starts[k]; break; }
    var left = (bytes[cur] || 0) * (1 - inC);
    for (var m = cur + 1; m < end; m++) left += bytes[m];
    var chapter = p.chapterTitle || '';
    // Libby's chapter is of its record's place; when that is behind the page shown, the contents entry of this file
    if (stale) { chapter = ''; B.toc().forEach(function (e) { var path = (e.path || '').split('#')[0]; for (var j = 0; j <= cur; j++) if (spine[j].path === path && (j < cur || !chapter)) chapter = e.title || ''; }); }
    // a file holding several chapters the contents do not list (The Curious Incident: one entry for the novel, its
    // chapters "2.", "3.", "5." ... run in at their paragraphs): the chapter is the last one begun by this page
    var inner = null;
    try { if (starts.filter(function (x) { return x === cur; }).length <= 1) inner = innerChapter(spine[cur], bytes[cur] || 0); } catch (e) {}
    if (inner) { chapter = inner.name; if (inner.left !== null) left = (bytes[cur] || 0) * inner.left; }
    var pages = Math.max(1, Math.round(total / BYTES_PER_PAGE));
    return {
      percent: at,
      libbyPercent: p.percentageOfBook || 0,
      settled: settled,
      spine: cur,
      chapterLeft: total > 0 ? left / total : 0,
      chapter: chapter,
      page: Math.min(pages, Math.floor(at * pages) + 1), pages: pages,
      bytes: total,
      bookmarked: !!BIF.objects.marksManager._bookmarkAtPlace(),
      offer: B.offer ? { percent: B.offer.percent, chapter: B.offer.chapter, stamp: B.offer.stamp } : null,
      trouble: !!B.trouble,
      turning: turning || turns.length > 0,
      mode: BIF.state.mode,
      uuid: p.uuid, stamp: p.timestamp
    };
  };

  /** A frame's address is the book file [path] (the whole name: "c1.xhtml" is not "xc1.xhtml"). */
  function srcIs(src, path) { return !!path && (src === path || src.slice(-path.length - 1) === '/' + path); }

  /** The place of the page on the screen, as a file index and the share of the file before it, from the chapter frame showing; or null. */
  function shownPlace(spine) {
    var frames = document.querySelectorAll('iframe');
    for (var i = 0; i < frames.length; i++) {
      var r = frames[i].getBoundingClientRect();
      if (r.width <= 0 || r.left > 0 || r.right <= 1) continue;
      var src = (frames[i].getAttribute('src') || '').split('?')[0].split('#')[0];
      for (var j = 0; j < spine.length; j++) {
        if (srcIs(src, spine[j].path)) return j + Math.min(0.999, Math.max(0, -r.left / r.width));
      }
    }
    return null;
  }

  /**
   * The chapters marked inside a chapter file, as the reading screen finds the ones its contents leave out
   * (engine/model/Contents.kt): headings (h1, h2), and a bare number that begins a paragraph ("23." in bold). Numbers
   * count up through a book and a list's start again at 1, so only the longest rising run of them is kept. Fewer than two
   * marks: the file is one chapter, and the contents name it. Kept per document; their places are read live.
   */
  function chapterMarks(doc) {
    if (doc.__bookedMarks) return doc.__bookedMarks;
    var found = [], nums = [];
    var els = doc.body ? doc.body.querySelectorAll('h1, h2, b, strong, span') : [];
    for (var i = 0; i < els.length; i++) {
      var e = els[i], t = (e.textContent || '').replace(/\s+/g, ' ').trim();
      if (!t) continue;
      if (/^H[12]$/.test(e.tagName)) { if (t.length <= 80) found.push({ el: e, name: t }); continue; }
      var m = /^(\d{1,4})\.?$/.exec(t);
      if (!m || e.querySelector('b, strong, span')) continue;
      var block = e.parentNode;
      while (block && block !== doc.body && !/^(P|DIV|LI|H[3-6])$/.test(block.tagName)) block = block.parentNode;
      if (!block || (block.textContent || '').replace(/^\s+/, '').indexOf(t) !== 0) continue;
      var up = e.parentNode;
      nums.push({ el: e, name: m[1], n: +m[1], at: found.length, look: e.tagName + '.' + e.className + '<' + (up ? up.tagName + '.' + up.className : '') });
      found.push(null);
    }
    // the longest strictly rising run of the numbers, among numbers marked up alike: a book's chapter numbers share one
    // markup, and its numbered lists another (2026-11-17, The Curious Incident's second file: "1." to "7." in a list
    // outran chapters 167 to 233 when all numbers were taken together, and the contents listed Chapter 1, 4, 6 ...)
    var looks = {};
    nums.forEach(function (x) { (looks[x.look] = looks[x.look] || []).push(x); });
    var run = [];
    Object.keys(looks).forEach(function (k) {
      var g = looks[k], len = [], prev = [], best = -1, r = [];
      for (var a = 0; a < g.length; a++) {
        len[a] = 1; prev[a] = -1;
        for (var b = 0; b < a; b++) if (g[b].n < g[a].n && len[b] + 1 > len[a]) { len[a] = len[b] + 1; prev[a] = b; }
        if (best < 0 || len[a] > len[best]) best = a;
      }
      for (var c = best; c >= 0; c = prev[c]) r.push(g[c]);
      if (r.length > run.length) run = r;
    });
    run.forEach(function (x) { found[x.at] = x; });
    var marks = found.filter(function (x) { return x; });
    doc.__bookedMarks = marks.length >= 2 ? marks : [];
    return doc.__bookedMarks;
  }

  /** The chapter this page is in, by the marks in its file's frame, and what is left of it (a share of the file); or null. */
  function innerChapter(item, fileBytes) {
    if (!item || fileBytes < 20000) return null;
    var frames = document.querySelectorAll('iframe'), vw = window.innerWidth;
    for (var i = 0; i < frames.length; i++) {
      var f = frames[i], r = f.getBoundingClientRect(), d = null;
      if (r.width <= 0 || r.left > 0 || r.right <= 0) continue;
      if (!srcIs((f.getAttribute('src') || '').split('?')[0].split('#')[0], item.path)) continue;
      try { d = f.contentDocument; } catch (e) {}
      if (!d || !d.body) continue;
      var marks = chapterMarks(d);
      if (!marks.length) return null;
      var x0 = -r.left, edge = x0 + vw - 1, last = null, next = null;
      for (var k = 0; k < marks.length; k++) {
        var x = marks[k].el.getBoundingClientRect().left;
        if (x < edge) last = marks[k]; else { next = x; break; }
      }
      if (!last) return null;
      return { name: last.name, left: next !== null ? Math.max(0, (next - x0) / r.width) : null };
    }
    return null;
  }

  B.toc = function () {
    var out = [];
    (function walk(list, depth) {
      for (var i = 0; list && i < list.length; i++) {
        var e = list[i];
        out.push({ title: e.title || '', path: e.path || '', depth: depth });
        if (e.contents) walk(e.contents, depth + 1);
      }
    })((BIF.map.nav || {}).toc, 0);
    return out;
  };

  /**
   * The contents with the chapters inside a file that its entries leave out (2026-11-17: The Curious Incident's
   * contents have one entry for the whole novel; its chapters, found for the status line by chapterMarks, belong in the
   * contents too). After an entry come the marks of the files it runs over, one level in, each { mark: its index }.
   * A file Libby has not loaded yet is asked for first (its own fetch, as for a note): B.contents() answers "wait" and
   * B.contentsResult() then gives "wait" or the list. A file not in after CONTENTS_WAIT_MS is left as its entry alone.
   */
  var CONTENTS_WAIT_MS = 5000;
  B.contentsOut = null;
  B.contentsResult = function () { var r = B.contentsOut; if (r === 'wait' || r === null) return 'wait'; B.contentsOut = null; return r; };
  B.contents = function () {
    var toc = B.toc(), spine = BIF.map.spine || [], bytes = [], index = [], starts = [];
    for (var i = 0; i < spine.length; i++) bytes.push(spine[i]['-odread-file-bytes'] || 0);
    toc.forEach(function (e) {
      var path = (e.path || '').split('#')[0], at = -1;
      for (var j = 0; j < spine.length; j++) if (spine[j].path === path) { at = j; break; }
      index.push(at); if (at >= 0) starts.push(at);
    });
    var count = function (j) { return starts.filter(function (x) { return x === j; }).length; };
    // the files each entry runs over that may hold chapters of their own: one entry at most begins there, and big enough
    var files = toc.map(function (e, k) {
      var s = index[k], out = [];
      if (s < 0) return out;
      var end = spine.length;
      for (var m = 0; m < starts.length; m++) if (starts[m] > s && starts[m] < end) end = starts[m];
      for (var f = s; f < end; f++) if (count(f) <= 1 && bytes[f] >= 20000) out.push(f);
      return out;
    });
    var docOf = function (f) {
      try { var c = componentOf(spine[f].path); var d = c && c.isLoaded && c.isLoaded() && c.frameBox && c.frameBox.contentDocument; return d && d.body ? d : null; } catch (e) { return null; }
    };
    var build = function () {
      var out = [];
      toc.forEach(function (e, k) {
        out.push({ title: e.title, path: e.path, depth: e.depth, file: index[k] });
        files[k].forEach(function (f) {
          var d = docOf(f); if (!d) return;
          var shares = markShares(f, d);
          chapterMarks(d).forEach(function (mk, n) { out.push({ title: mk.name, path: spine[f].path, depth: e.depth + 1, mark: n, file: f, share: shares[n] }); });
        });
      });
      // the row holding each bookmark (2026-11-17: the contents should show where one is): the last row that
      // begins at or before the bookmark's place, its file and its share of that file as Libby keeps it (place.floc)
      bookmarkPlaces().forEach(function (fl) {
        var f = Math.floor(fl), sh = fl - f, hit = -1;
        for (var r = 0; r < out.length; r++) {
          var x = out[r];
          if (x.file < 0 || x.file > f) continue;
          if (x.file === f && x.mark !== undefined && !(x.share <= sh + 0.002)) continue;
          if (x.file === f && x.mark === undefined && hit >= 0 && out[hit].file === f) continue;
          hit = r;
        }
        if (hit >= 0) out[hit].bookmarked = true;
      });
      return out;
    };
    var needed = []; files.forEach(function (fs) { fs.forEach(function (f) { if (!docOf(f)) needed.push(f); }); });
    if (!needed.length) return build();
    needed.forEach(function (f) { try { var c = componentOf(spine[f].path); if (c && c.fetch) c.fetch(); } catch (e) {} });
    var t0 = Date.now();
    B.contentsOut = 'wait';
    (function look() {
      if (needed.every(function (f) { return docOf(f); }) || Date.now() - t0 > CONTENTS_WAIT_MS) { B.contentsOut = build(); return; }
      setTimeout(look, 100);
    })();
    return 'wait';
  };

  /** Libby's bookmarks in this book, each as its place number (the file's index and the share of it before the mark). */
  function bookmarkPlaces() {
    var out = [];
    try { collections().bookmark.all.forEach(function (m) { var fl = m.place && m.place.floc; if (typeof fl === 'number' && isFinite(fl) && fl >= 0) out.push(fl); }); } catch (e) {}
    return out;
  }

  /**
   * Where each chapter mark of file [f] begins, as a share of the file the way Libby counts a place: by its laid-out
   * columns when the file is in a frame with a width (the mark's left over the frame's width), else by the words before it.
   */
  function markShares(f, d) {
    var marks = chapterMarks(d), spine = BIF.map.spine || [], frames = document.querySelectorAll('iframe'), width = 0, doc = null;
    for (var i = 0; i < frames.length; i++) {
      var r = frames[i].getBoundingClientRect();
      if (r.width > 0 && srcIs((frames[i].getAttribute('src') || '').split('?')[0].split('#')[0], spine[f].path)) {
        try { doc = frames[i].contentDocument; width = r.width; } catch (e) {}
        if (doc && doc.body) break;
      }
    }
    if (doc && doc.body && width > 0) {
      var laid = chapterMarks(doc);
      if (laid.length === marks.length) return laid.map(function (m) { return Math.max(0, m.el.getBoundingClientRect().left / width); });
    }
    var total = (d.body.textContent || '').length || 1;
    return marks.map(function (m) {
      var range = d.createRange(); range.setStart(d.body, 0); range.setStartBefore(d.body.firstChild || d.body); range.setEndBefore(m.el);
      return range.toString().length / total;
    });
  }

  /** Opens the page where chapter mark [n] of file [path] begins (B.contents), as a highlight is opened: true when Libby took it. */
  B.seekMark = function (path, n) {
    try {
      var comp = componentOf(path), spool = BIF.context.spool;
      if (!comp) return false;
      BIF.objects.compass.seek({ component: comp, finder: function (c) {
        var mk = chapterMarks(c.frameBox.contentDocument)[n];
        return spool.rectangleToFloc(c, mk.el.getClientRects()[0]);
      } });
      return true;
    } catch (e) { return false; }
  };

  /**
   * A link in the book under (x, y), CSS pixels. A footnote (a link inside the book to a place with words) is answered
   * with its words, "note:" and the text, for the app to show over the page: the page stays put and so does Libby's
   * reading place (2026-11-14: tapping a footnote did nothing; a.click() reached Libby, which ignored it). A note in
   * a file not laid out yet is fetched: "wait", then B.noteResult() gives "note:...", "" (none) or "wait". Another link
   * inside the book (a contents entry) is opened with Libby's compass: "followed". One to anywhere else is handed back for
   * the app to open outside: its address. None: "".
   */
  B.note = null;
  B.noteResult = function () { var n = B.note; if (!n) return ''; if (n === 'wait') return 'wait'; B.note = null; return n; };

  /** The words of the note at element id in doc: the element's own block (aside, list item, paragraph); "" when none. */
  function noteText(doc, id) {
    if (!doc || !id) return '';
    var el = doc.getElementById(id);
    if (!el) { try { el = doc.querySelector('[name="' + id.replace(/"/g, '') + '"]'); } catch (e) {} }
    if (!el) return '';
    var own = (el.textContent || '').replace(/\s+/g, ' ').trim();
    var block = /^(ASIDE|LI|P|DIV|SECTION|DD|TD|BLOCKQUOTE)$/.test(el.tagName) && own.length > 3 ? el
      : (el.closest && el.closest('aside, li, p, dd, div, section, blockquote')) || el;
    var t = (block.textContent || '').replace(/\s+/g, ' ').trim();
    return t.length > 2000 ? t.slice(0, 2000) + '…' : t;
  }

  /** Libby's component for one of the book's files (it loads and lays out that file), or null. */
  function componentOf(path) {
    try {
      var spine = BIF.map.spine || [];
      for (var i = 0; i < spine.length; i++) if (spine[i].path === path) {
        var pos = spine[i]['-odread-spine-position'];
        return BIF.context.spine.byPosition(pos === undefined ? i : pos) || null;
      }
    } catch (e) {}
    return null;
  }

  /** The book's file a link goes to, as Libby's list names it (for its compass); "" when it is not one of them. */
  function spinePathOf(u) {
    var spine = BIF.map.spine || [], path = decodeURIComponent(u.pathname);
    for (var i = 0; i < spine.length; i++) { var p = spine[i].path || spine[i].href || ''; if (p && srcIs(path, p)) return p; }
    return '';
  }

  /**
   * The link under a point, or within a finger's width of it: a footnote's mark is a character or two, smaller than the
   * fingertip (2026-11-14). The nearest of the points tried, out to 14 CSS px.
   */
  function linkNear(doc, x, y) {
    var steps = [[0, 0], [0, -6], [0, 6], [-6, 0], [6, 0], [-6, -6], [6, -6], [-6, 6], [6, 6],
      [0, -12], [0, 12], [-12, 0], [12, 0], [-10, -10], [10, -10], [-10, 10], [10, 10]];
    for (var s = 0; s < steps.length; s++) {
      var el = doc.elementFromPoint(x + steps[s][0], y + steps[s][1]), a = el && el.closest && el.closest('a[href]');
      if (a) return a;
    }
    return null;
  }

  /** A link at the very start of its paragraph, or marked as one: a note's link back to where it was cited. */
  function isBackLink(a) {
    var kind = ((a.getAttribute('epub:type') || '') + ' ' + (a.getAttribute('role') || '')).toLowerCase();
    if (/backlink/.test(kind)) return true;
    if (/noteref/.test(kind)) return false;
    var block = a.closest('p, li, aside, dd, div, blockquote');
    if (!block) return false;
    var before = document.createRange ? a.ownerDocument.createRange() : null;
    if (!before) return false;
    before.setStart(block, 0); before.setEndBefore(a);
    return before.toString().replace(/\s+/g, '') === '';
  }

  B.link = function (x, y) {
    var frames = document.querySelectorAll('iframe');
    for (var i = 0; i < frames.length; i++) {
      var r = frames[i].getBoundingClientRect();
      if (x < r.left || x >= r.right || y < r.top || y >= r.bottom) continue;
      try {
        var doc = frames[i].contentDocument, a = linkNear(doc, x - r.left, y - r.top);
        if (!a) return '';
        var u = new URL(a.getAttribute('href'), doc.baseURI);
        var here = new URL(doc.baseURI);
        var inside = u.origin === here.origin || (u.protocol === 'https:' && (u.hostname === 'libbyapp.com' || /\.libbyapp\.com$/.test(u.hostname)));
        if (!inside) return (u.protocol === 'http:' || u.protocol === 'https:' || u.protocol === 'mailto:') ? u.href : '';
        var id = decodeURIComponent((u.hash || '').slice(1)), sameFile = u.pathname === here.pathname;
        // the note in a file already laid out: this chapter's frame or another one
        // a link back from a note to the text (the note's own number, at the start of the note): followed, not shown
        var back = isBackLink(a);
        var t = back ? '' : sameFile ? noteText(doc, id) : '';
        for (var k = 0; !t && !back && id && k < frames.length; k++) {
          try { var d = frames[k].contentDocument; if (d && new URL(d.baseURI).pathname === u.pathname) t = noteText(d, id); } catch (e) {}
        }
        if (t) return 'note:' + t;
        var path = spinePathOf(u);
        if (id && !sameFile && !back && path) {
          // a note in a file Libby has not laid out: Libby loads that file into its frame (its own fetch: the files are
          // asked for with a signed address), the note is read there; failing that, the page opens at the note
          B.note = 'wait';
          var comp = componentOf(path), t0 = Date.now(), asked = false;
          var look = function () {
            var n = '';
            try {
              if (comp && !asked && !(comp.isLoaded && comp.isLoaded())) { asked = true; comp.fetch(); }
              var d = comp && comp.frameBox && comp.frameBox.contentDocument;
              n = noteText(d, id);
            } catch (err) {}
            if (n) { B.note = 'note:' + n; return; }
            if (!comp || Date.now() - t0 > 3000) { B.note = B.seek(path + '#' + id) !== false ? 'followed' : ''; return; }
            setTimeout(look, 100);
          };
          look();
          return 'wait';
        }
        if (path && B.seek(path + (id ? '#' + id : '')) !== false) return 'followed';
        a.click();
        return 'followed';
      } catch (e) { return ''; }
    }
    return '';
  };

  // ---------------------------------------------------------------- selection

  /** The chapter frame under (x, y), CSS pixels of the page, with the point inside it. */
  function frameAt(x, y) {
    var frames = document.querySelectorAll('iframe');
    for (var i = 0; i < frames.length; i++) {
      var r = frames[i].getBoundingClientRect();
      if (x < r.left || x >= r.right || y < r.top || y >= r.bottom) continue;
      try { var d = frames[i].contentDocument; if (d && d.body) return { frame: frames[i], doc: d, x: x - r.left, y: y - r.top }; } catch (e) {}
    }
    return null;
  }

  var WORD = /[\p{L}\p{N}'’-]/u;

  /** The whole word at (x, y) in a chapter document, as a Range between two points in its text; null off the text. */
  function wordAt(doc, x, y) {
    var rg = doc.caretRangeFromPoint(x, y);
    if (!rg || rg.startContainer.nodeType !== 3) return null;
    var node = rg.startContainer, t = node.nodeValue, a = rg.startOffset;
    // a point just past a word's last letter (the caret goes between characters) still means that word
    if (!(a < t.length && WORD.test(t[a])) && a > 0 && WORD.test(t[a - 1])) a--;
    if (!(a < t.length && WORD.test(t[a]))) return null;
    var z = a;
    while (a > 0 && WORD.test(t[a - 1])) a--;
    while (z < t.length && WORD.test(t[z])) z++;
    var w = doc.createRange(); w.setStart(node, a); w.setEnd(node, z);
    return w;
  }

  /** A range's boxes in the page's CSS pixels, one per line: [[left, top, right, bottom], ...]. */
  function boxes(range, frame) {
    var f = frame.getBoundingClientRect(), list = range.getClientRects(), lines = [];
    for (var i = 0; i < list.length; i++) {
      var r = list[i];
      if (r.width < 1 || r.height < 1) continue;
      var b = [r.left + f.left, r.top + f.top, r.right + f.left, r.bottom + f.top], cy = (b[1] + b[3]) / 2, merged = false;
      for (var j = 0; j < lines.length; j++) {
        var l = lines[j];
        if (cy > l[1] && cy < l[3]) { l[0] = Math.min(l[0], b[0]); l[1] = Math.min(l[1], b[1]); l[2] = Math.max(l[2], b[2]); l[3] = Math.max(l[3], b[3]); merged = true; break; }
      }
      if (!merged) lines.push(b);
    }
    return lines.map(function (l) { return l.map(function (v) { return Math.round(v * 10) / 10; }); });
  }

  function selection() {
    var s = B.sel;
    if (!s) return null;
    return { text: BIF.objects.pincer.toFormattedText(s.range).trim(), rects: boxes(s.range, s.frame) };
  }

  /** Selects the word at (x, y): {text, rects} for the app to draw, or null off the text. */
  B.selectAt = function (x, y) {
    B.sel = null;
    var f = frameAt(x, y); if (!f) return null;
    var w = wordAt(f.doc, f.x, f.y); if (!w) return null;
    B.sel = { frame: f.frame, doc: f.doc, range: w };
    return selection();
  };

  /** True when point (n2, o2) comes after point (n1, o1) in the document. */
  function after(doc, n1, o1, n2, o2) { var r = doc.createRange(); r.setStart(n1, o1); return r.comparePoint(n2, o2) > 0; }

  /** The end of the word that starts at (node, off), or its start when the word ends there. */
  function wordEdge(node, off, forward) {
    if (node.nodeType !== 3) return off;
    var t = node.nodeValue, i = off;
    if (forward) while (i < t.length && WORD.test(t[i])) i++; else while (i > 0 && WORD.test(t[i - 1])) i--;
    return i;
  }

  /**
   * Moves one end of the selection to the word at (x, y) while the other end stays, so the selection grows or shrinks
   * under the finger. When the moving end passes the fixed one they swap, the fixed word stays in, and the finger keeps
   * the end it holds: "swapped" tells the app it now holds the other end (as on the reading screen).
   */
  B.extendTo = function (x, y, movingStart) {
    var s = B.sel; if (!s) return null;
    var f = frameAt(x, y); if (!f || f.doc !== s.doc) return selection();
    var w = wordAt(f.doc, f.x, f.y); if (!w) return selection();
    var d = s.doc, r = d.createRange(), swapped = false, a = s.range;
    if (!movingStart) {
      var fs = [a.startContainer, a.startOffset];
      if (after(d, fs[0], fs[1], w.endContainer, w.endOffset)) { r.setStart(fs[0], fs[1]); r.setEnd(w.endContainer, w.endOffset); }
      else { r.setStart(w.startContainer, w.startOffset); r.setEnd(fs[0], wordEdge(fs[0], fs[1], true)); swapped = true; }
    } else {
      var fe = [a.endContainer, a.endOffset];
      if (after(d, w.startContainer, w.startOffset, fe[0], fe[1])) { r.setStart(w.startContainer, w.startOffset); r.setEnd(fe[0], fe[1]); }
      else { r.setStart(fe[0], wordEdge(fe[0], fe[1], false)); r.setEnd(w.endContainer, w.endOffset); swapped = true; }
    }
    if (r.collapsed) return selection();
    s.range = r;
    var out = selection(); out.swapped = swapped;
    return out;
  };

  B.unselect = function () { B.sel = null; try { BIF.objects.pincer.reset(); } catch (e) {} return true; };

  // ---------------------------------------------------------------- highlights and bookmarks (Libby's marks)

  function collections() { return BIF.objects.marksManager.collections; }

  /** Libby's mark with this id, found by comparing ids (its own lookup by id picks the wrong mark). */
  function markById(uuid) {
    var c = collections(), names = ['highlight', 'bookmark'];
    for (var n = 0; n < names.length; n++) {
      var all = c[names[n]].all;
      for (var i = 0; i < all.length; i++) if (all[i].uuid === uuid) return all[i];
    }
    return null;
  }

  function attrs(m) { return (m._ && m._.attributes) || {}; }

  function chapterOf(m) {
    var a = attrs(m);
    return a.chapterTitle || (m.place && m.place.chapter && m.place.chapter.title) || '';
  }

  function percentOf(m) {
    var p = m.place && m.place.percentageOfBook;
    return typeof p === 'number' && isFinite(p) ? p : (attrs(m).percentageOfBook || 0);
  }

  /** The selection as one of Libby's highlights, with a note when one is given: the new mark's id, or "". */
  B.highlight = function (note) {
    var s = B.sel; if (!s) return '';
    var comp = BIF.context.ruler.componentForDocument(s.doc); if (!comp) return '';
    var before = {}, all = collections().highlight.all, i;
    for (i = 0; i < all.length; i++) before[all[i].uuid] = true;
    // Libby's pincer makes the selection it keeps a highlight from; its own selection dialog is kept from opening
    var picked = null;
    var h = BIF.events.on('bifocal:selection', function (e) { picked = e.m; BIF.events.stop(e); }, true);
    try { BIF.objects.pincer.reset(); BIF.objects.pincer.select(comp, s.range.cloneRange()); } catch (e) {}
    BIF.events.off(h);
    if (!picked) { B.unselect(); return ''; }
    BIF.objects.marksManager.highlightSelection(picked, '#FFB');
    B.unselect();
    all = collections().highlight.all;
    var made = null;
    for (i = 0; i < all.length; i++) if (!before[all[i].uuid]) made = all[i];
    if (!made) return '';
    if (note) BIF.objects.marksManager.setMarkNote(made, note);
    return made.uuid;
  };

  /**
   * The highlight under (x, y) and its boxes on this page; null when none. A tap just above or below a line counts for
   * that line's highlight, and when two highlights on neighbouring lines both lie that close, the nearer one wins.
   */
  B.markAt = function (x, y) {
    var wards = (BIF.objects.stencil._ && BIF.objects.stencil._.wards) || [], best = null, bestGap = Infinity;
    var W = window.innerWidth, H = window.innerHeight;
    for (var i = 0; i < wards.length; i++) {
      var w = wards[i];
      if (!w.label || w.label.indexOf('highlight-') !== 0) continue;
      var rects = [], gap = Infinity;
      (w.regions || []).forEach(function (r) {
        if (!r.mask || r.mask.style.display === 'none') return;
        var b = r.mask.getBoundingClientRect();
        // a highlight running over a page break has boxes on the pages either side too: not on this screen
        if (b.width < 1 || b.right <= 0 || b.left >= W || b.bottom <= 0 || b.top >= H) return;
        rects.push([b.left, b.top, b.right, b.bottom]);
        if (x < b.left || x > b.right || y < b.top - 6 || y > b.bottom + 10) return;
        gap = Math.min(gap, y < b.top ? b.top - y : y > b.bottom ? y - b.bottom : 0);
      });
      if (gap < bestGap) { best = { w: w, rects: rects }; bestGap = gap; }
    }
    if (!best) return null;
    var m = markById(best.w.label.slice(10));
    return m ? { uuid: m.uuid, quote: attrs(m).quote || m.excerpt || '', note: m.note || '', chapter: chapterOf(m), percent: percentOf(m), rects: best.rects } : null;
  };

  /** Every bookmark and highlight on this loan in Libby, for the app's lists. */
  B.marks = function () {
    var c = collections();
    return {
      bookmarks: c.bookmark.all.map(function (m) { return { uuid: m.uuid, chapter: chapterOf(m), percent: percentOf(m) }; }),
      highlights: c.highlight.all.map(function (m) { return { uuid: m.uuid, quote: attrs(m).quote || m.excerpt || '', note: m.note || '', chapter: chapterOf(m), percent: percentOf(m) }; })
    };
  };

  B.setNote = function (uuid, note) { var m = markById(uuid); if (!m) return false; BIF.objects.marksManager.setMarkNote(m, note || ''); return true; };

  /** Removes that one mark (Libby's own removal by id would pick the wrong one). */
  B.unmark = function (uuid) { var m = markById(uuid); if (!m) return false; BIF.objects.marksManager.removeMark(m); return true; };

  /** Opens the page a mark is on: a highlight's first words exactly, when its chapter can be read; else Libby's place for it. */
  B.goToMark = function (uuid) {
    var m = markById(uuid); if (!m) return false;
    var a = attrs(m);
    if (a.locatorA && a.locatorZ) {
      try {
        var comp = BIF.context.spine.byPosition(a.locatorA.spinePosition), L = BIF.objects.pincer.properties.locator;
        if (comp && L) {
          BIF.objects.compass.seek({ component: comp, finder: function (c) {
            var r = L.locatorsToRange(a.locatorA, a.locatorZ, c.frameBox.contentDocument);
            return BIF.context.spool.rectangleToFloc(c, r.getClientRects()[0]);
          } });
          return true;
        }
      } catch (e) {}
    }
    return m.place ? !!m.place.seek() : false;
  };

  /**
   * Puts a bookmark on this page, or takes one off it: true when Libby did. Taking off removes that one bookmark only
   * (Libby's own ribbon removes every bookmark on the page, which could include ones made on another device).
   */
  B.bookmark = function (on) {
    var mm = BIF.objects.marksManager, here = mm._bookmarkAtPlace();
    if (on && !here) BIF.events.dispatch('bifocal:page:bookmarked');
    if (!on && here) { mm.removeMark(here); mm._checkPageForBookmarks(); }
    return on ? !!mm._bookmarkAtPlace() : !!here && !markById(here.uuid);
  };

  /** Sends Libby the marks made since its last send (it waits a few seconds after each), so they reach its other devices. */
  B.flush = function () { try { BIF.objects.activity._flushQueuesNow(); return true; } catch (e) { return false; } };

  // ---------------------------------------------------------------- search (Libby's own)

  function plainHit(excerpt) {
    // Libby wraps the hit in <b>…</b>; the words around it are plain text, not HTML
    var a = excerpt.indexOf('<b>'), z = excerpt.indexOf('</b>');
    if (a < 0 || z < a) return { text: excerpt, a: 0, z: 0 };
    var hit = excerpt.slice(a + 3, z), text = excerpt.slice(0, a) + hit + excerpt.slice(z + 4);
    return { text: text, a: a, z: a + hit.length };
  }

  /** Starts Libby's search for q through the whole book; its hits are read with found(). */
  B.search = function (q) {
    q = (q || '').trim();
    if (!q) return false;
    var sm = BIF.objects.searchManager;
    if (!B.searchHandler) B.searchHandler = BIF.events.on('bifocal:search:results', function (e) {
      // stopSearch() before each new search leaves only the running one answering; its server batch may spell the
      // query its own way (Libby sends it unencoded) and must still count, since Libby ends the search on it
      var m = e.m, s = B.found_;
      // a batch with no range is Libby's server failing; its pass through the chapters in the page goes on
      if (!s || !m || !m.range) return;
      // what answered: Libby's server (the whole book), or the last batch of Libby's own pass through the chapters, with
      // Libby's count of the chapters that pass could not fetch (a pass that skipped none searched every chapter)
      if (m.source === 'server') s.server = true;
      else { s.skipped = Math.max(s.skipped || 0, m.skipped || 0); if (!m.pending) s.spider = true; }
      if (m.range[0] === 0) s.list = [];
      (m.chapters || []).forEach(function (c) {
        (c.results || []).forEach(function (r) {
          var h = plainHit(r.excerpt || '');
          s.list.push({ r: r, excerpt: h.text, hitStart: h.a, hitEnd: h.z, chapter: c.chapter || '', spine: r.locatorA ? r.locatorA.spinePosition : -1 });
        });
      });
    });
    try { sm.stopSearch(); BIF.objects.stencil.remove('search-result'); } catch (e) {}
    B.found_ = { q: q, list: [], skipped: 0 };
    sm.searchFor(q);
    return true;
  };

  /**
   * The hits so far (each with its index here), whether Libby has finished looking, what answered (its server, or the
   * end of its own pass through the chapters; neither when the search ended with no answer), how many chapters that
   * pass could not fetch, and the first hit from this page on.
   */
  B.found = function () {
    var s = B.found_ || { q: '', list: [] }, done = !BIF.objects.searchManager._.activeSearch;
    return {
      q: s.q, done: done, first: done ? firstFromHere(s.list) : -1, server: !!s.server, spider: !!s.spider, skipped: s.skipped || 0,
      results: s.list.map(function (h, i) { return { i: i, excerpt: h.excerpt, hitStart: h.hitStart, hitEnd: h.hitEnd, chapter: h.chapter, spine: h.spine }; })
    };
  };

  /**
   * The first hit on this page or after it, as the reading screen searches forward from the page: later chapter files
   * by their order, and hits in this chapter by where their words lie (pages before this one sit to its left).
   * The first hit in the book when none follows; -1 when the list is empty.
   */
  function firstFromHere(list) {
    if (!list.length) return -1;
    var cur = BIF.objects.compass.place.toHash().spinePosition || 0, comp = null, doc = null, L = null, fr = null;
    try { comp = BIF.context.spine.byPosition(cur); doc = comp.frameBox.contentDocument; fr = comp.frameBox.getBoundingClientRect(); L = BIF.objects.pincer.properties.locator; } catch (e) {}
    for (var i = 0; i < list.length; i++) {
      var h = list[i];
      if (h.spine > cur) return i;
      if (h.spine < cur) continue;
      try {
        var r = L.locatorToRange(h.r.locatorA, doc).getClientRects()[0];
        if (r && r.left + fr.left >= -2) return i;
      } catch (e) { return i; }
    }
    return 0;
  }

  /** Opens the page of hit i, where Libby outlines it. */
  B.showResult = function (i) {
    var s = B.found_, h = s && s.list[i];
    if (!h || !h.r.reachable) return false;
    BIF.objects.searchManager.seekToResult(h.r);
    return true;
  };

  B.endSearch = function () { B.found_ = null; try { BIF.events.dispatch('bifocal:search:reset'); } catch (e) {} return true; };

  /*
   * ------------------------------------------------------------------ the reader's own copy, for reading offline
   * Libby's reader fetches each part of the book into a frame of its own as it needs it, and the web engine keeps what
   * it fetched in its cache (the parts are sent cacheable for a day; the app's offline opening mode serves the cache
   * even when expired, and keeps the cache while a loan is wanted offline). The copy is that: the app asks the reader
   * to fetch every part, one after another, by the reader's own fetch (the same it uses to lay the book out), and
   * reports how far along it is. Nothing of the book passes this way, and nothing of it is stored by the app: the
   * reader decodes its parts as it always did, and its own expiry check stands. (The reader's first layout sweep did
   * fetch every part, but its measurements are kept by the reader between openings, so a later opening fetches none.)
   */
  var walk = null, PART_TIMEOUT_MS = 20000;

  function components() { var s = BIF.context.spine, out = []; for (var i = 0; i < s.length; i++) { var c = s.byIndex(i); if (c) out.push(c); } return out; }

  /**
   * One step of walk [w]: the next part fetched. Each step answers to its own walk, not to whichever is current: a part's
   * answer that comes after the copy was let go (or asked for again) must not throw inside Libby's callback chain, nor
   * count for, or start a second walker on, a newer walk. A walk let go or replaced stops where it is.
   */
  function walkOn(w) {
    if (walk !== w || !w.running) return;
    var cs = w.parts;
    while (w.at < cs.length) {
      var c = cs[w.at++];
      if (c.isLoaded && c.isLoaded()) { w.done++; continue; }
      var fired = false, timer = setTimeout(function () { if (!fired) { fired = true; w.failed++; w.error = 'a part of the book did not load'; walkOn(w); } }, PART_TIMEOUT_MS);
      try {
        c.fetch(function () {
          if (fired) return;
          fired = true; clearTimeout(timer);
          if (c.healthy === false) { w.failed++; w.error = 'a part of the book did not load'; } else w.done++;
          setTimeout(function () { walkOn(w); }, 50);
        });
      } catch (e) { if (!fired) { fired = true; clearTimeout(timer); w.failed++; w.error = String(e && e.message || e); setTimeout(function () { walkOn(w); }, 50); } }
      return;
    }
    w.running = false;
  }

  /** Keep (on): every part fetched by the reader, in order. Let go (off): nothing in the page (the app lets the cache go). */
  B.offline = function (on) {
    try {
      if (!BIF.context || !BIF.context.spine) return { ok: false, why: "Libby's reader has not laid the book out yet" };
      if (!on) { walk = null; return { ok: true, via: 'nothing to do' }; }
      if (walk && walk.running) return { ok: true, via: 'walking' };
      var parts = components();
      if (!parts.length) return { ok: false, why: "Libby's reader has no parts of this book yet" };
      walk = { parts: parts, total: parts.length, at: 0, done: 0, failed: 0, error: '', running: true };
      walkOn(walk);
      return { ok: true, via: 'walk ' + parts.length };
    } catch (e) { return { ok: false, why: String(e && e.message || e) }; }
  };

  /** How far the copy is: {stored, progress (0..100 or -1), error}. */
  B.offlineState = function () {
    try {
      if (!walk) return { stored: false, progress: -1, error: '' };
      var seen = walk.done + walk.failed;
      return { stored: !walk.running && walk.failed === 0 && walk.done >= walk.total, progress: walk.total ? Math.round(100 * seen / walk.total) : -1,
        error: (!walk.running && walk.failed) ? (walk.failed + ' of ' + walk.total + ' parts of the book did not load') : '' };
    } catch (e) { return { stored: false, progress: -1, error: String(e && e.message || e) }; }
  };

  /** What the reader offers around its copy, names only (for a look on the device; no book content). */
  B.offlineProbe = function () {
    var all = (BIF.objects.commands && BIF.objects.commands.all) || [], cmds = [];
    for (var i = 0; i < all.length; i++) { var n = all[i].attributes && all[i].attributes.name; if (n) cmds.push(n); }
    var loaded = 0, parts = components();
    for (var k = 0; k < parts.length; k++) if (parts[k].isLoaded && parts[k].isLoaded()) loaded++;
    return { commands: cmds, objects: Object.keys(BIF.objects || {}), state: Object.keys(BIF.state || {}), parts: parts.length, loaded: loaded, walk: walk && { total: walk.total, done: walk.done, failed: walk.failed, running: walk.running },
      caches: !!window.caches, serviceWorker: !!(navigator.serviceWorker && navigator.serviceWorker.controller) };
  };
})();
