# My Reading / 我的阅读

## 截图展示

<table>
<tr>
<td align="center"><img src="docs/screenshots/shelf-root.jpg" width="260" alt="书架"></td>
<td align="center"><img src="docs/screenshots/shelf-folder.jpg" width="260" alt="文件夹"></td>
<td align="center"><img src="docs/screenshots/reader.jpg" width="260" alt="阅读"></td>
</tr>
<tr>
<td align="center">书架</td>
<td align="center">文件夹</td>
<td align="center">阅读</td>
</tr>
</table>

A local-only Android e-book reader in the spirit of Moon+ Reader Pro.
No INTERNET permission, no network code. Books are read in place through
a user-picked folder (SAF) and are never modified or deleted.

Formats: TXT (UTF-8/GBK/UTF-16 auto-detect, 第X章 chapter splitting),
EPUB (embedded cover + NCX chapters), PDF (PdfRenderer, page mode),
MOBI (self-written PalmDB/PalmDOC parser, EXTH metadata, Huff/CDIC
attempt; DRM books are refused, never circumvented), UMD (self-written
text-type parser; comic UMD not supported).

The bookshelf mirrors the on-disk folder structure — folders are the
categories. Reading progress is stored as (chapter, char offset), so it
survives font-size changes. Bundled font: one CJK Kai font, shown bold;
system font as the alternative. Default theme: pale-yellow aged book
paper. System TTS read-aloud for text formats.
