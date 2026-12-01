# My Reading v1.0.16 — Build Report

**Release:** https://github.com/dannycom888/MyReading/releases/tag/v1.0.16
**APK:** MyReading-1.0.16.apk — 12,325,091 B, SHA-256 `da29d15a7586bc34846250e9da405c5324d74ef88c81894b6bcf6d9297493c66` (local == GitHub asset digest)
**Package/version:** com.dannycom888.myreading, versionCode 17 / versionName 1.0.16
**Signature:** shared keystore, cert SHA-256 `1336ee0aefc229c3f0e6c025060ec0267825dbfc83f8799c3981dd74ea2befcc`
**Permissions:** INTERNET only
**Tests:** 289 green, 0 failures (283 baseline + 6 new)

## The one fix: folder-of-images books STILL failed to open on device

Every folder book （菊花笑典 at Book/漫画/菊花笑典/, BT西游第1季， 西天取精/1) failed
with 「这本书打开失败」 through v1.0.13 (fromSingleUri), v1.0.14 and v1.0.15
(both fromTreeUri). The JPGs are ordinary, the folders are ordinary, and the
scanner's own walk lists them fine — the break was always in reconstructing
the listing from the stored URI string.

### What the androidx.documentfile 1.0.1 sources actually say

Read from the shipped AAR (`androidx.documentfile:documentfile:1.0.1`,
gradle cache `documentfile-1.0.1.aar` → classes.jar, javap bytecode):

1. **There is no `DocumentsContractApi21` / `prepareTreeUri` in 1.0.1.**
   The jar contains only DocumentFile, DocumentsContractApi19,
   RawDocumentFile, SingleDocumentFile, TreeDocumentFile.
   `DocumentFile.fromTreeUri` is implemented inline:

   ```java
   String documentId = DocumentsContract.getTreeDocumentId(treeUri);  // TREE ROOT id
   if (DocumentsContract.isDocumentUri(context, treeUri)) {
       documentId = DocumentsContract.getDocumentId(treeUri);         // /document/ id
   }
   return new TreeDocumentFile(null, context,
           DocumentsContract.buildDocumentUriUsingTree(treeUri, documentId));
   ```

   So for our stored URI (`content://…/tree/<rootId>/document/<folderId>`)
   the handle names the target folder **only if the framework's
   `DocumentsContract.isDocumentUri(context, uri)` recognises the stored
   URI on that device/provider**. When it does not, fromTreeUri silently
   keeps the tree-root id — no exception, no log.

2. **`TreeDocumentFile.listFiles()`** enumerates
   `buildChildDocumentsUriUsingTree(mUri, getDocumentId(mUri))` with the
   single-column projection `document_id`, wrapping each returned id in
   `buildDocumentUriUsingTree(mUri, childId)`. It **catches every
   Exception from the query** (`Log.w("DocumentFile", "Failed query: …")`)
   and returns whatever it collected — so a wrong-directory enumeration
   and a provider failure both degrade to an empty/partial array,
   indistinguishable from a genuinely empty folder.

3. **`SingleDocumentFile.listFiles()`** is literally
   `throw new UnsupportedOperationException()` (no-arg, null message) —
   the v1.0.13 root cause, reconfirmed.

Net effect on device: the v1.0.14/15 handle pointed at the tree root,
listFiles() returned the root's children (subdirectories such as 漫画）,
TreeDocs' image filter (`isFile && isImageFile`) dropped every one, and
the reader built a FolderProvider with 0 pages → 「这本书打开失败」.
JVM tests could never see any of this: DocumentFile does not run there.

### The fix (no DocumentFile tree semantics on stored URIs, anywhere)

1. **Direct DocumentsContract enumeration** (`data/TreeDocs.kt`,
   rewritten). Both ids are parsed out of the stored URI by the new
   pure function `ImageBooks.docIdsOf(pathSegments)`:
   `[tree, treeId, document, docId]` → both ids; `[tree, treeId]` →
   docId = treeId (plain tree URI fallback); `[document, docId]` →
   tree-less form. Enumeration is
   `DocumentsContract.buildChildDocumentsUriUsingTree(dirUri, folderDocId)`
   + a ContentResolver query (document_id, _display_name, mime_type);
   directories are skipped by mime type, images kept by name, child
   URIs rebuilt with `buildDocumentUriUsingTree`, natural filename
   order as before. Return type is now `List<Uri>`; both consumers
   (Covers, ImageReaderActivity FolderProvider) updated.

2. **The scanner is the primary source of truth**
   (`data/LibraryScanner.kt`). The walk already holds live
   DocumentFile handles whose listing is known-good — it synthesises
   the IMAGES entry from that very listing. It now also writes the
   ordered child page URIs into ImagePageCache at synthesis time,
   under the entry's exact identity (uri | total image bytes |
   newest image mtime). Reader and Covers already preferred the
   cached list; the live enumeration is now only a fallback for a
   cache miss.

3. **Poisoned state purged** (`data/ImagePageCache.kt`). The table
   header is bumped `imagepages-v1` → `imagepages-v2`, so every
   v1.0.14/15-era table — including any wrong-directory folder
   listing — is discarded on first read and re-paid exactly once.
   And `putFolderChildren` now refuses empty lists outright: an
   empty enumeration of an IMAGES folder is an error, never a
   cacheable result.

### Tests

- `ImageBooksTest`: `docIdsOf` — tree+document form (incl. an SD-card
  volume id), plain tree form, bare document form, and rejection of
  non-document shapes (truncated tree/document, children form, junk).
- `ImagePageCacheTest`: an empty folder listing writes NO table file
  at all; a well-formed v1 FOLDER table reads as a miss under v2 and
  the book recovers with a fresh v2 put under the same key.
- All 283 baseline tests green; BUKA / EPUB-image / MOBI-image / PSD
  provider behaviour untouched.

### Device check owed

- 《菊花笑典》 (Book/漫画/菊花笑典/, a01.jpg, a02.jpg, …): opens, pages
  in filename order, cover = a01.jpg. First open after install may
  re-list once (v1 tables are discarded); the shelf scan primes the
  list, so in practice the first tap should already be served from
  the scanner-written table.
- BT西游第1季 and 西天取精/1: same expectation.
- No regression expected for 封神榜 (image MOBI), the BUKA sample,
  蔡志忠 comic EPUBs, PSD/DOCX opens.
