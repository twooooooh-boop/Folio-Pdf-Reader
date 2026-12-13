# Folio

A PDF reader and editor for Android. Everything happens on the device; the app has no internet permission.

## Build

Android Studio: open this folder and run. GitHub Actions: push to `main`; `.github/workflows/build.yml` builds a signed release APK and publishes it as a release (`Folio-v<run>.apk`). Same layout as the CodePad project, so the same Termux push flow works.

## What it does

- Home screen: open, scan, themes and settings; a "Continue reading" card; recent files as a list or grid with search, pinning and confirmed clearing. 12 themes plus Follow system, previewed before applying.
- Two reading modes: scroll (continuous) and book view (one page at a time, swipe sideways). Toggle with the book icon left of the page slider. On a screen wider than tall, book view can show two pages side by side (Settings; the cover sits alone, like a printed book). Auto-scroll (menu) reads hands-free in scroll view; tap the page to stop.
- Page slider above the tools: pinch or double-tap to zoom it for long documents (page numbers appear as you zoom; two fingers pan it); drag to travel; coloured dots mark pages that hold drawings, markup, text, notes, pictures or shapes. Tap a dot for a preview panel of what is on that page, with Locate (jump to it) and Close.
- Smooth continuous reading: tiled rendering, pinch / double-tap zoom, fling, fast scroller, night mode, remembers your page.
- Text selection (long-press, drag), copy, search with highlighted results (matches Indic vowel-sign spellings, joiners, Arabic diacritics and presentation forms; Bengali and Hindi words extracted in drawing order are put back in writing order), contents (outline), tappable links.
- Marks: pen, highlighter, highlight (4 colours) / underline / strike-through of selected text, rectangle, oval, line, arrow, text box, sticky note, pictures, signature, eraser.
- Stamps for forms and reviews: check marks, crosses, dots, rings, rubber stamps (Approved, Draft, Confidential and more), today's date, your own initials and custom text stamps. Pick one, then tap the page as often as you like.
- Scan to PDF: photograph pages or pick photos; Folio finds the page edges, straightens and cleans each page (original, auto, grey, black and white), then saves a new PDF or adds the pages to the open document.
- Real redaction: mark areas with the redact tool, from selected text, or "Redact all" on search results; Apply blacks them out for good (the page becomes a picture, so the hidden text is truly gone), flattens forms and clears the document info.
- Bookmarks (flags on the page slider), recent files with thumbnails, settings, and a crash report you can share.
- Page tools (More tools): crop pages, page numbers, watermark, export pages as pictures, document info; "Reduce file size" when saving a copy.
- Everything stays editable: text boxes (font, bold, italic, alignment, size, colour, background, border, corners), shapes (line colour and thickness, fill, opacity, dashed / dotted, corner radius, arrowheads), pictures (move, resize, opacity).
- Select tool: move, resize, recolor, duplicate, delete; unlimited undo / redo.
- Marks are saved as real PDF annotations (with appearance streams), so other PDF apps show them. Reopening a file saved by Folio makes the marks editable again.
- Form filling (text, checkbox, radio, dropdown / list).
- Pages: thumbnails, rotate, delete, reorder, insert blank, add pages from another PDF, extract pages to a new file.
- Save (floppy icon with an unsaved-changes dot), save as new (switches to the new file), save a copy, flatten, password-protect (AES-256), share, print.
- Pen: with a stylus, strokes follow the pressure (thicker the harder you press); the widths are saved in the PDF and stay editable. Settings can turn this off.
- Large files: a warning with what to expect when a file has over 500 pages or 40 MB, progress boxes for slow page changes, and one-pass page lookups so thousands of pages open and search without stalling.
- Accessibility: every icon has a spoken label, TalkBack can step pages with scroll gestures, optional larger buttons. Pen: once a stylus is used, fingers scroll and zoom instead of drawing. A short tour runs on first launch (Settings: Quick tour).
- Password-protected PDFs open with a password prompt; PDFs whose permissions forbid editing are read-only.

## Layout

- `PdfDoc.kt` document engine (PdfRenderer for drawing, PDFBox for structure, text, forms, saving)
- `PdfView.kt` the reading surface and all touch tools
- `Annot.kt` annotation model, undo / redo
- `AnnotPdf.kt` writing and reading annotations in the PDF file
- `MainActivity.kt` screens, tools, saving; `Panels.kt` dialogs; `Home.kt` home screen; `Themes.kt` colour themes and background; `Ui.kt` icons and styling
- `app/folio.keystore` signing key, committed so every build installs over the last
