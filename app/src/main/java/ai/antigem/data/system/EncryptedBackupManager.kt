package ai.antigem.data.system

import android.content.Context
import android.net.Uri
import android.util.Base64
import ai.antigem.data.local.LocalEnvironmentManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** A friendly failure for backup/restore (wrong passphrase, damaged archive, unsafe path, ...). */
class BackupException(message: String, cause: Throwable? = null) : Exception(message, cause)

data class BackupHeader(
    val formatVersion: Int,
    val createdAt: Long,
    val iterations: Int,
    val kdf: String
)

data class BackupEntry(
    val path: String,
    val sizeBytes: Long
)

data class BackupPreview(
    val createdAt: Long,
    val formatVersion: Int,
    val iterations: Int,
    val totalBytes: Long,
    val entries: List<BackupEntry>
)

data class BackupResult(
    val entryCount: Int,
    val plainBytes: Long,
    val encryptedBytes: Long,
    val createdAt: Long,
    val fileName: String,
    val uri: Uri? = null,
    val file: File? = null
)

data class RestoreResult(
    val restoredFiles: Int,
    val skippedFiles: Int,
    val backupCreatedAt: Long
)

/**
 * Encrypted backup & restore for Reet's local JSON / Markdown state.
 *
 * Format (`.reetbackup`):
 * - 8-byte magic `REETBK01`
 * - 4-byte big-endian header length
 * - UTF-8 JSON header (format, created_at, cipher, kdf, iterations, base64 salt, base64 IV)
 * - ciphertext of a ZIP archive, encrypted with AES-256-GCM; the whole header prefix is bound as AAD.
 *
 * Key derivation: PBKDF2WithHmacSHA256 (210 000 iterations, random 32-byte salt; falls back to
 * PBKDF2WithHmacSHA1 only on Android 7.x where SHA-256 PBKDF2 is missing, recorded in the header).
 *
 * Included: `filesDir/{smartlife,guardian,creator,companion,analytics}`, pet pack metadata
 * (`filesDir/pets/packs/<id>/meta.json` and `source/pack.json`) and `~/.antigem/reet_learning_log.md`.
 * Keystore material, private keys and the rest of the app are never read or exported.
 */
object EncryptedBackupManager {
    const val FILE_EXTENSION = "reetbackup"
    const val MIME_TYPE = "application/octet-stream"

    private val MAGIC = "REETBK01".toByteArray(Charsets.US_ASCII)
    private const val FORMAT_VERSION = 1
    private const val KDF_SHA256 = "PBKDF2WithHmacSHA256"
    private const val KDF_SHA1 = "PBKDF2WithHmacSHA1"
    private const val ITERATIONS = 210_000
    private const val SALT_BYTES = 32
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private const val MAX_HEADER_BYTES = 64 * 1024
    private const val MAX_ENTRIES = 20_000
    private const val MAX_SINGLE_SOURCE_BYTES = 64L * 1024 * 1024
    private const val MAX_SINGLE_RESTORE_BYTES = 128L * 1024 * 1024
    private const val MAX_RESTORE_BYTES = 512L * 1024 * 1024
    private const val MANIFEST_NAME = "manifest.json"
    private const val STATE_ROOT = "files"
    private const val LEARNING_LOG = "home/.antigem/reet_learning_log.md"

    private val STATE_FOLDERS = listOf("smartlife", "guardian", "creator", "companion", "analytics")
    private val PET_PACK_METADATA_FILES = listOf("meta.json", "source/pack.json")
    private val SECRET_SUFFIXES = listOf(".jks", ".keystore", ".p12", ".pfx", ".pem", ".key")
    private val SECRET_NAMES = setOf("id_rsa", "id_ed25519", "id_ecdsa", "id_dsa")

    private data class SourceEntry(val archivePath: String, val file: File)
    private data class Decrypted(val header: BackupHeader, val zipFile: File)

    // ------------------------------------------------------------------------------------------------ public API

    fun defaultBackupDir(context: Context): File =
        File(context.applicationContext.filesDir, "backups")

    fun defaultBackupFileName(now: Long = System.currentTimeMillis()): String =
        "reet-backup-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(now))}.$FILE_EXTENSION"

    /** True when [file] starts with the Reet backup magic header. */
    fun isBackupFile(file: File): Boolean = runCatching {
        file.inputStream().use { input ->
            val head = ByteArray(MAGIC.size)
            if (readAtMost(input, head) != MAGIC.size) return@use false
            head.contentEquals(MAGIC)
        }
    }.getOrDefault(false)

    /** Reads only the clear header (no passphrase needed) for display/preview. Null when not a valid backup. */
    fun inspectHeader(file: File): BackupHeader? = runCatching {
        file.inputStream().use { readHeaderOnly(DataInputStream(BufferedInputStream(it))) }
    }.getOrNull()

    fun inspectHeaderFromUri(context: Context, uri: Uri): BackupHeader? = runCatching {
        val input = context.applicationContext.contentResolver.openInputStream(uri) ?: return@runCatching null
        input.use { readHeaderOnly(DataInputStream(BufferedInputStream(it))) }
    }.getOrNull()

    /** Creates an encrypted backup at [outFile] (blocking IO; call on a background dispatcher). */
    fun createBackup(
        context: Context,
        passphrase: String,
        outFile: File,
        onProgress: ((String) -> Unit)? = null
    ): BackupResult {
        validatePassphrase(passphrase)
        val app = context.applicationContext
        val createdAt = System.currentTimeMillis()
        val entries = collectSourceEntries(app)
        onProgress?.invoke("Packing ${entries.size} files...")
        val workDir = workDir(app)
        val plainZip = File.createTempFile("reet_plain_", ".zip", workDir)
        try {
            writePlainZip(plainZip, buildManifest(entries, createdAt), entries)
            val plainBytes = plainZip.length()
            outFile.parentFile?.mkdirs()
            onProgress?.invoke("Encrypting with AES-256-GCM...")
            encryptToFile(plainZip, outFile, passphrase, createdAt)
            return BackupResult(
                entryCount = entries.size,
                plainBytes = plainBytes,
                encryptedBytes = outFile.length(),
                createdAt = createdAt,
                fileName = outFile.name,
                file = outFile
            )
        } finally {
            plainZip.delete()
        }
    }

    /** Creates an encrypted backup and writes it to a Storage Access Framework [uri]. */
    fun createBackupToUri(
        context: Context,
        passphrase: String,
        uri: Uri,
        onProgress: ((String) -> Unit)? = null
    ): BackupResult {
        val app = context.applicationContext
        val tmpOut = File.createTempFile("reet_encrypted_", ".$FILE_EXTENSION", workDir(app))
        try {
            val result = createBackup(app, passphrase, tmpOut, onProgress)
            onProgress?.invoke("Saving backup...")
            val out = app.contentResolver.openOutputStream(uri, "wt")
                ?: throw BackupException("Cannot write to the selected location")
            out.use { stream ->
                FileInputStream(tmpOut).use { input -> input.copyTo(stream) }
            }
            return result.copy(
                fileName = uri.lastPathSegment?.substringAfterLast('/') ?: tmpOut.name,
                uri = uri,
                file = null
            )
        } finally {
            tmpOut.delete()
        }
    }

    /** Decrypts and lists the backup manifest without touching any app state. */
    fun previewBackup(context: Context, passphrase: String, file: File): BackupPreview {
        validatePassphrase(passphrase)
        return file.inputStream().use { previewFromStream(context, passphrase, it) }
    }

    fun previewBackupFromUri(context: Context, passphrase: String, uri: Uri): BackupPreview {
        validatePassphrase(passphrase)
        val input = context.applicationContext.contentResolver.openInputStream(uri)
            ?: throw BackupException("Cannot open the selected backup file")
        return input.use { previewFromStream(context, passphrase, it) }
    }

    /** Restores a backup file into the app's state folders (validates every path first). */
    fun restoreBackup(
        context: Context,
        passphrase: String,
        file: File,
        onProgress: ((String) -> Unit)? = null
    ): RestoreResult {
        validatePassphrase(passphrase)
        return file.inputStream().use { restoreFromStream(context, passphrase, it, onProgress) }
    }

    fun restoreBackupFromUri(
        context: Context,
        passphrase: String,
        uri: Uri,
        onProgress: ((String) -> Unit)? = null
    ): RestoreResult {
        validatePassphrase(passphrase)
        val input = context.applicationContext.contentResolver.openInputStream(uri)
            ?: throw BackupException("Cannot open the selected backup file")
        return input.use { restoreFromStream(context, passphrase, it, onProgress) }
    }

    // ------------------------------------------------------------------------------------------------ source collection

    private fun collectSourceEntries(app: Context): List<SourceEntry> {
        val out = LinkedHashMap<String, SourceEntry>()
        val filesRoot = app.filesDir

        for (folder in STATE_FOLDERS) {
            val dir = File(filesRoot, folder)
            if (!dir.isDirectory) continue
            val rootCanon = runCatching { dir.canonicalFile }.getOrNull() ?: continue
            dir.walkTopDown().onEnter { it == dir || !it.name.startsWith(".") }.forEach { f ->
                if (out.size >= MAX_ENTRIES || !f.isFile) return@forEach
                val canon = runCatching { f.canonicalFile }.getOrNull() ?: return@forEach
                if (!canon.path.startsWith(rootCanon.path + File.separator)) return@forEach
                if (f.name.startsWith(".") || isSecretKeyFile(f.name)) return@forEach
                if (f.length() > MAX_SINGLE_SOURCE_BYTES) return@forEach
                val rel = f.relativeTo(dir).path.replace(File.separatorChar, '/')
                val archivePath = "$STATE_ROOT/$folder/$rel"
                out[archivePath] = SourceEntry(archivePath, f)
            }
        }

        // Pet packs: metadata only (no baked sheets/atlases, no raw Keystore/private key material).
        val petsRoot = File(filesRoot, "pets/packs")
        if (petsRoot.isDirectory) {
            petsRoot.listFiles()?.sortedBy { it.name }?.forEach { pack ->
                if (out.size >= MAX_ENTRIES || !pack.isDirectory || pack.name.startsWith(".")) return@forEach
                for (rel in PET_PACK_METADATA_FILES) {
                    val f = File(pack, rel)
                    if (!f.isFile || f.length() > MAX_SINGLE_SOURCE_BYTES) continue
                    val archivePath = "$STATE_ROOT/pets/packs/${pack.name}/$rel"
                    out[archivePath] = SourceEntry(archivePath, f)
                }
            }
        }

        val learningLog = File(LocalEnvironmentManager.getHomeDir(app), ".antigem/reet_learning_log.md")
        if (learningLog.isFile && learningLog.length() <= MAX_SINGLE_SOURCE_BYTES) {
            out[LEARNING_LOG] = SourceEntry(LEARNING_LOG, learningLog)
        }

        return out.values.sortedBy { it.archivePath }
    }

    private fun isSecretKeyFile(name: String): Boolean {
        val lower = name.lowercase(Locale.US)
        if (lower in SECRET_NAMES) return true
        if (SECRET_SUFFIXES.any { lower.endsWith(it) }) return true
        return lower.contains("keystore") || lower.contains("private_key") || lower.contains("privatekey")
    }

    private fun buildManifest(entries: List<SourceEntry>, createdAt: Long): JSONObject {
        val array = JSONArray()
        var total = 0L
        for (entry in entries) {
            val size = entry.file.length()
            total += size
            array.put(JSONObject().put("path", entry.archivePath).put("size", size))
        }
        return JSONObject()
            .put("format", FORMAT_VERSION)
            .put("app", "AntiGem")
            .put("created_at", createdAt)
            .put("total_bytes", total)
            .put("entries", array)
    }

    private fun writePlainZip(plainZip: File, manifest: JSONObject, entries: List<SourceEntry>) {
        ZipOutputStream(BufferedOutputStream(FileOutputStream(plainZip))).use { zos ->
            zos.putNextEntry(ZipEntry(MANIFEST_NAME))
            zos.write(manifest.toString(2).toByteArray(Charsets.UTF_8))
            zos.closeEntry()
            for (entry in entries) {
                val ze = ZipEntry(entry.archivePath).apply { time = entry.file.lastModified() }
                zos.putNextEntry(ze)
                entry.file.inputStream().use { input -> input.copyTo(zos) }
                zos.closeEntry()
            }
        }
    }

    // ------------------------------------------------------------------------------------------------ encryption

    private fun validatePassphrase(passphrase: String) {
        if (passphrase.length < 4) throw BackupException("Passphrase must be at least 4 characters")
    }

    private fun encryptToFile(plainZip: File, outFile: File, passphrase: String, createdAt: Long) {
        val salt = randomBytes(SALT_BYTES)
        val iv = randomBytes(IV_BYTES)
        val kdf = preferredKdf()
        val key = deriveKey(passphrase, salt, ITERATIONS, kdf)
        try {
            val header = JSONObject()
                .put("format", FORMAT_VERSION)
                .put("app", "AntiGem")
                .put("created_at", createdAt)
                .put("cipher", "AES-256-GCM")
                .put("kdf", kdf)
                .put("iterations", ITERATIONS)
                .put("salt", Base64.encodeToString(salt, Base64.NO_WRAP))
                .put("iv", Base64.encodeToString(iv, Base64.NO_WRAP))
            val headerBytes = header.toString().toByteArray(Charsets.UTF_8)
            if (headerBytes.size > MAX_HEADER_BYTES) throw BackupException("Backup header is too large")
            val prefix = buildPrefix(headerBytes)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(prefix)
            // Stream AES-GCM manually (update + doFinal) so the authentication tag is always written and verified.
            FileOutputStream(outFile).use { fos ->
                fos.write(prefix)
                FileInputStream(plainZip).use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        val chunk = cipher.update(buffer, 0, n)
                        if (chunk != null && chunk.isNotEmpty()) fos.write(chunk)
                    }
                }
                val tail = cipher.doFinal()
                if (tail.isNotEmpty()) fos.write(tail)
                fos.flush()
            }
        } finally {
            key.fill(0)
        }
    }

    private fun preferredKdf(): String = try {
        SecretKeyFactory.getInstance(KDF_SHA256)
        KDF_SHA256
    } catch (_: Exception) {
        KDF_SHA1
    }

    private fun deriveKey(passphrase: String, salt: ByteArray, iterations: Int, kdf: String): ByteArray {
        val chars = passphrase.toCharArray()
        val spec = PBEKeySpec(chars, salt, iterations, 256)
        try {
            return SecretKeyFactory.getInstance(kdf).generateSecret(spec).encoded
        } catch (e: Exception) {
            throw BackupException("Could not derive encryption key", e)
        } finally {
            spec.clearPassword()
            chars.fill('\u0000')
        }
    }

    private fun randomBytes(size: Int): ByteArray =
        ByteArray(size).also { SecureRandom().nextBytes(it) }

    private fun buildPrefix(headerBytes: ByteArray): ByteArray =
        ByteBuffer.allocate(MAGIC.size + 4 + headerBytes.size)
            .put(MAGIC)
            .putInt(headerBytes.size)
            .put(headerBytes)
            .array()

    private fun readHeaderOnly(dis: DataInputStream): BackupHeader {
        val magic = ByteArray(MAGIC.size)
        dis.readFully(magic)
        if (!magic.contentEquals(MAGIC)) throw BackupException("Not a Reet backup file")
        val length = dis.readInt()
        if (length <= 0 || length > MAX_HEADER_BYTES) throw BackupException("Backup header is damaged")
        val headerBytes = ByteArray(length)
        dis.readFully(headerBytes)
        val json = runCatching { JSONObject(String(headerBytes, Charsets.UTF_8)) }
            .getOrElse { throw BackupException("Backup header is damaged", it) }
        return parseHeader(json)
    }

    private fun parseHeader(json: JSONObject): BackupHeader {
        val format = json.optInt("format", 0)
        if (format <= 0 || format > FORMAT_VERSION) throw BackupException("Unsupported backup format ($format)")
        if (json.optString("cipher") != "AES-256-GCM") throw BackupException("Unsupported backup encryption")
        val kdf = json.optString("kdf")
        if (kdf != KDF_SHA256 && kdf != KDF_SHA1) throw BackupException("Unsupported key derivation")
        val iterations = json.optInt("iterations", 0)
        if (iterations !in 10_000..2_000_000) throw BackupException("Backup header is damaged")
        val createdAt = json.optLong("created_at", 0L)
        return BackupHeader(format, createdAt, iterations, kdf)
    }

    /** Decrypts into a temporary ZIP file; throws [BackupException] on wrong passphrase/damage. */
    private fun decryptToZip(context: Context, passphrase: String, input: InputStream): Decrypted {
        val app = context.applicationContext
        val tmpZip = File.createTempFile("reet_decrypted_", ".zip", workDir(app))
        try {
            val dis = DataInputStream(BufferedInputStream(input))
            val magic = ByteArray(MAGIC.size)
            dis.readFully(magic)
            if (!magic.contentEquals(MAGIC)) throw BackupException("This is not a Reet encrypted backup file")
            val length = dis.readInt()
            if (length <= 0 || length > MAX_HEADER_BYTES) throw BackupException("Backup header is damaged")
            val headerBytes = ByteArray(length)
            dis.readFully(headerBytes)
            val json = runCatching { JSONObject(String(headerBytes, Charsets.UTF_8)) }
                .getOrElse { throw BackupException("Backup header is damaged", it) }
            val header = parseHeader(json)
            val salt = decodeBase64(json.optString("salt"))
            val iv = decodeBase64(json.optString("iv"))
            if (salt.size < 16 || iv.size !in 12..16) throw BackupException("Backup header is damaged")

            val prefix = buildPrefix(headerBytes)
            val key = deriveKey(passphrase, salt, header.iterations, header.kdf)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            try {
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
                cipher.updateAAD(prefix)
                // Read ciphertext ourselves and call doFinal() so a bad passphrase or tampered file always fails here.
                FileOutputStream(tmpZip).use { fos ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = dis.read(buffer)
                        if (n < 0) break
                        val chunk = cipher.update(buffer, 0, n)
                        if (chunk != null && chunk.isNotEmpty()) fos.write(chunk)
                    }
                    val tail = cipher.doFinal()
                    if (tail.isNotEmpty()) fos.write(tail)
                    fos.flush()
                }
            } catch (e: BackupException) {
                throw e
            } catch (e: Exception) {
                throw BackupException("Wrong passphrase or damaged backup file", e)
            } finally {
                key.fill(0)
            }

            // Must be a readable ZIP archive.
            try {
                ZipFile(tmpZip).use { zf ->
                    val entries = zf.entries()
                    while (entries.hasMoreElements()) entries.nextElement()
                }
            } catch (e: Exception) {
                throw BackupException("Backup content is not a valid archive", e)
            }
            return Decrypted(header, tmpZip)
        } catch (e: BackupException) {
            tmpZip.delete()
            throw e
        } catch (e: Exception) {
            tmpZip.delete()
            throw BackupException("Could not read backup: ${e.message ?: "unknown error"}", e)
        }
    }

    private fun decodeBase64(raw: String): ByteArray {
        if (raw.isEmpty()) throw BackupException("Backup header is damaged")
        return runCatching { Base64.decode(raw, Base64.NO_WRAP) }
            .getOrElse { throw BackupException("Backup header is damaged", it) }
    }

    // ------------------------------------------------------------------------------------------------ preview & restore

    private fun previewFromStream(context: Context, passphrase: String, input: InputStream): BackupPreview {
        val decrypted = decryptToZip(context, passphrase, input)
        try {
            ZipFile(decrypted.zipFile).use { zf ->
                val (manifestCreatedAt, entries) = readManifest(zf)
                return BackupPreview(
                    createdAt = manifestCreatedAt ?: decrypted.header.createdAt,
                    formatVersion = decrypted.header.formatVersion,
                    iterations = decrypted.header.iterations,
                    totalBytes = entries.sumOf { it.sizeBytes },
                    entries = entries
                )
            }
        } finally {
            decrypted.zipFile.delete()
        }
    }

    private fun readManifest(zf: ZipFile): Pair<Long?, List<BackupEntry>> {
        var manifestCreatedAt: Long? = null
        val entries = ArrayList<BackupEntry>()
        val manifestEntry = zf.getEntry(MANIFEST_NAME)
        if (manifestEntry != null) {
            runCatching {
                val bytes = zf.getInputStream(manifestEntry).use { it.readBytes() }
                val json = JSONObject(String(bytes, Charsets.UTF_8))
                manifestCreatedAt = json.optLong("created_at", 0L).takeIf { it > 0 }
                val array = json.optJSONArray("entries")
                if (array != null) {
                    for (i in 0 until array.length()) {
                        val item = array.optJSONObject(i) ?: continue
                        val path = item.optString("path")
                        if (path.isNotEmpty()) entries.add(BackupEntry(path, item.optLong("size", 0L)))
                    }
                }
            }
        }
        if (entries.isEmpty()) {
            val all = zf.entries()
            while (all.hasMoreElements()) {
                val e = all.nextElement()
                if (e.isDirectory || e.name == MANIFEST_NAME) continue
                entries.add(BackupEntry(e.name, e.size.coerceAtLeast(0L)))
            }
            entries.sortBy { it.path }
        }
        return manifestCreatedAt to entries
    }

    private fun restoreFromStream(
        context: Context,
        passphrase: String,
        input: InputStream,
        onProgress: ((String) -> Unit)?
    ): RestoreResult {
        val decrypted = decryptToZip(context, passphrase, input)
        try {
            onProgress?.invoke("Checking archive paths...")
            return restoreFromDecrypted(context, decrypted, onProgress)
        } finally {
            decrypted.zipFile.delete()
        }
    }

    private fun restoreFromDecrypted(
        context: Context,
        decrypted: Decrypted,
        onProgress: ((String) -> Unit)?
    ): RestoreResult {
        val app = context.applicationContext
        var restored = 0
        var skipped = 0
        var totalDeclared = 0L
        var totalWritten = 0L
        ZipFile(decrypted.zipFile).use { zf ->
            val plan = ArrayList<Pair<ZipEntry, File>>()
            val all = zf.entries()
            while (all.hasMoreElements()) {
                val entry = all.nextElement()
                if (entry.isDirectory || entry.name == MANIFEST_NAME) continue
                val name = entry.name
                if (!isSafeEntryName(name)) throw BackupException("Unsafe path in backup: $name")
                val target = mapSafeTarget(app, name)
                if (target == null) {
                    skipped++
                    continue
                }
                if (entry.size > 0) totalDeclared += entry.size
                if (totalDeclared > MAX_RESTORE_BYTES) throw BackupException("Backup is too large to restore safely")
                plan.add(entry to target)
            }
            plan.forEachIndexed { index, (entry, target) ->
                onProgress?.invoke("Restoring ${entry.name} (${index + 1}/${plan.size})")
                target.parentFile?.mkdirs()
                val tmp = File(target.parentFile, ".${target.name}.reetrestore")
                var written = 0L
                try {
                    zf.getInputStream(entry).use { input ->
                        FileOutputStream(tmp).use { out ->
                            val buffer = ByteArray(16 * 1024)
                            while (true) {
                                val n = input.read(buffer)
                                if (n < 0) break
                                written += n
                                totalWritten += n
                                if (written > MAX_SINGLE_RESTORE_BYTES || totalWritten > MAX_RESTORE_BYTES) {
                                    throw BackupException("Backup is too large to restore safely")
                                }
                                out.write(buffer, 0, n)
                            }
                        }
                    }
                    if (target.exists()) target.delete()
                    if (!tmp.renameTo(target)) {
                        FileInputStream(tmp).use { src -> FileOutputStream(target).use { dst -> src.copyTo(dst) } }
                        tmp.delete()
                    }
                    if (entry.time > 0) target.setLastModified(entry.time)
                    restored++
                } catch (e: BackupException) {
                    tmp.delete()
                    throw e
                } catch (e: Exception) {
                    tmp.delete()
                    throw BackupException("Could not restore ${entry.name}: ${e.message ?: "error"}", e)
                }
            }
        }
        return RestoreResult(restored, skipped, decrypted.header.createdAt)
    }

    /** Rejects absolute paths, backslashes, drive letters and any `..` / `.` / empty segment (zip-slip). */
    private fun isSafeEntryName(name: String): Boolean {
        if (name.isEmpty() || name.length > 1024) return false
        if (name.startsWith("/") || name.contains('\\') || name.contains('\u0000') || name.contains(':')) return false
        val parts = name.split('/')
        return parts.none { it.isEmpty() || it == "." || it == ".." }
    }

    /** Maps an archive path to its canonical target under the allowed roots; null = safe but unsupported (skipped). */
    private fun mapSafeTarget(app: Context, name: String): File? {
        val filesRoot = app.filesDir
        val homeRoot = LocalEnvironmentManager.getHomeDir(app)
        val target: File
        val root: File
        when {
            name == LEARNING_LOG -> {
                root = homeRoot
                target = File(homeRoot, ".antigem/reet_learning_log.md")
            }
            isAllowedPetMetadata(name) -> {
                root = filesRoot
                target = File(filesRoot, name.removePrefix("$STATE_ROOT/"))
            }
            STATE_FOLDERS.any { name.startsWith("$STATE_ROOT/$it/") } -> {
                root = filesRoot
                target = File(filesRoot, name.removePrefix("$STATE_ROOT/"))
            }
            else -> return null
        }
        val rootCanon = runCatching { root.canonicalFile }.getOrElse {
            throw BackupException("Cannot resolve backup target folder")
        }
        val targetCanon = runCatching { target.canonicalFile }.getOrElse {
            throw BackupException("Unsafe path in backup: $name")
        }
        val rootPath = rootCanon.path
        if (targetCanon == rootCanon || !targetCanon.path.startsWith(rootPath + File.separator)) {
            throw BackupException("Unsafe path in backup: $name")
        }
        return targetCanon
    }

    private fun isAllowedPetMetadata(name: String): Boolean {
        val p = name.split('/')
        if (p.size == 5) {
            return p[0] == STATE_ROOT && p[1] == "pets" && p[2] == "packs" && p[4] == "meta.json"
        }
        if (p.size == 6) {
            return p[0] == STATE_ROOT && p[1] == "pets" && p[2] == "packs" && p[4] == "source" && p[5] == "pack.json"
        }
        return false
    }

    private fun workDir(app: Context): File =
        File(app.cacheDir, "reet_backup_work").apply { mkdirs() }

    private fun readAtMost(input: InputStream, buffer: ByteArray): Int {
        var offset = 0
        while (offset < buffer.size) {
            val n = input.read(buffer, offset, buffer.size - offset)
            if (n < 0) break
            offset += n
        }
        return offset
    }
}
