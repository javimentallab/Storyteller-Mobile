# Changelog

The notes of each published version are in `fastlane/metadata/android/<language>/changelogs/<versionCode>.txt`.
This file collects what is done and not yet published.

## Unreleased

## 1.2.0 — 2026-11-30

### Added
- Share a book by message. *Share* in a book's menu sends its EPUB or, if it is narrated or half narrated, a
  `.storyteller` file (one ZIP with the EPUB, each chapter's audio, the synced text and where you were
  listening) through the system's share sheet: WhatsApp, Telegram, email or any app that takes a file. If the
  book has both, you choose; it shows how big each one is and warns over 2 GB (WhatsApp and Telegram) or 25 MB
  (email). The file is written to the app's cache, with a progress bar and Cancel; no new permissions.
- Open a book that arrives: a `.storyteller` or an EPUB opens from *Open with…* or *Share with…* in WhatsApp,
  Telegram, the email app or the file manager, and from *Open a file* in the library. A `.storyteller` goes into
  the library with its chapters, text and listening place, ready to listen with the text following the voice;
  an EPUB opens in *Narrate*. What a file is goes by its content, not by its name or type. If a book with that
  title is already there, it asks whether to add it as a separate copy and never touches the one you have.
  Files that aren't valid, have paths outside the book or come from a newer version are refused with a clear
  message. The same format as Storyteller on a computer, in both directions (MP3 from the computer plays as it
  is). No server is involved.

### Changed
- The library's buttons are four boxes of the same size, in two rows: *Narrate EPUB*, *Import audiobook*,
  *Translate* and *Open a file*. Each label has room for two lines in any language.
- Licence: PolyForm Noncommercial 1.0.0 instead of MIT. Versions published before stay under MIT.
- Privacy policy and terms of use, in the 18 languages (last updated 2 December 2026). The policy says what a
  shared copy contains (the book, its narrated audio, subtitles and listening place; never the voice recording,
  access keys or server addresses), that it stays in the app's cache until another book is shared, and that
  files already sent to other apps aren't deleted when the app is uninstalled. The terms add that buying the app
  grants no rights over its source code, and that distributing audio with another person's voice without that
  person's permission is not allowed. `NOTICE` says how the licence applies in Spain (Spanish law and courts,
  without prejudice to consumer rules), and `CONTRIBUTING` asks for a written rights assignment before
  accepting code.

### Fixed
- Roman numerals in Spanish, such as «siglo XXI», are read as numbers, as on the desktop, instead of being
  spelled out letter by letter.

### Removed
- *Bring books from the desktop*, which fetched the finished chapters of the desktop's books from `st_server`.
  Sharing by message replaces it. Narrating through `st_server` stays as it was. Books brought before stay in
  the library.
