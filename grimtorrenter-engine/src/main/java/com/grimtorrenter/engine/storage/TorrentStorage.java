package com.grimtorrenter.engine.storage;

import com.grimtorrenter.engine.metainfo.MultiFileTorrent;
import com.grimtorrenter.engine.metainfo.SingleFileTorrent;
import com.grimtorrenter.engine.metainfo.TorrentFile;
import com.grimtorrenter.engine.metainfo.TorrentMetadata;

import java.io.Closeable;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Maps a torrent's overall byte-offset space onto one or more files on
 * disk. Deliberately knows nothing about "pieces" - see design_docs/0016
 * for why this and PieceManager are independent siblings rather than one
 * depending on the other.
 *
 * <p>Doesn't hold its own open FileChannels - every read()/write() borrows one from a shared
 * FileHandlePool for the duration of that single call, rather than opening every file once at
 * construction and holding it for the torrent's whole lifetime (see design_docs/0047).
 * Concurrent read()/write() calls from multiple threads (e.g. multiple peer connections
 * delivering blocks at once) stay safe under this: FileChannel's positional read/write
 * overloads (the ones used below, not the stream-style ones) are safe for concurrent use per
 * the FileChannel contract even when two callers are borrowing the same pooled channel at
 * once, and the slice list itself is built once at construction and never mutated after.
 */
public final class TorrentStorage implements Closeable {

    private final List<FileSlice> slices;
    private final FileHandlePool pool;
    private final Path contentPath;

    private TorrentStorage(List<FileSlice> slices, FileHandlePool pool, Path contentPath) {
        this.slices = slices;
        this.pool = pool;
        this.contentPath = contentPath;
    }

    /** Where the torrent's content is: the file itself for a single-file torrent, the torrent's
     * own top-level directory for a multi-file one. What a qBittorrent client calls
     * content_path (design_docs/0107). */
    public Path contentPath() {
        return contentPath;
    }

    /** For every caller that doesn't want a bounded file-handle budget - tests, mainly. See
     * FileHandlePool.unbounded(). */
    public static TorrentStorage create(TorrentMetadata metadata, Path baseDirectory) throws IOException {
        return create(metadata, baseDirectory, FileHandlePool.unbounded());
    }

    public static TorrentStorage create(TorrentMetadata metadata, Path baseDirectory, FileHandlePool pool)
            throws IOException {
        TorrentStorage storage = open(metadata, baseDirectory, pool);
        storage.allocate();
        return storage;
    }

    /** Works out where every file lives without touching the disk - nothing is created. For a
     * caller that needs to look before it allocates: restoring a torrent whose files may have
     * been deleted (missingFiles()), where create()'s pre-allocation would quietly put empty
     * files back. Call allocate() before the first read()/write(). See design_docs/0088. */
    public static TorrentStorage open(TorrentMetadata metadata, Path baseDirectory, FileHandlePool pool) {
        List<FileSlice> slices = new ArrayList<>();
        Path contentPath = baseDirectory.resolve(metadata.name());
        switch (metadata) {
            case SingleFileTorrent single ->
                    slices.add(new FileSlice(0, single.length(), contentPath));
            case MultiFileTorrent multi -> {
                Path torrentDir = contentPath;
                long offset = 0;
                for (TorrentFile file : multi.files()) {
                    Path filePath = torrentDir;
                    for (String segment : file.pathSegments()) {
                        filePath = filePath.resolve(segment);
                    }
                    slices.add(new FileSlice(offset, file.length(), filePath));
                    offset += file.length();
                }
            }
        }
        requireInside(baseDirectory, slices);
        return new TorrentStorage(slices, pool, contentPath);
    }

    /** Second line of defence behind MetainfoParser's own name/path checks: no file may resolve
     * outside baseDirectory, whatever TorrentMetadata it was built from. See design_docs/0090. */
    private static void requireInside(Path baseDirectory, List<FileSlice> slices) {
        Path base = baseDirectory.toAbsolutePath().normalize();
        for (FileSlice slice : slices) {
            Path resolved = slice.path().toAbsolutePath().normalize();
            if (!resolved.startsWith(base) || resolved.equals(base)) {
                throw new StorageException("Torrent file " + slice.path() + " resolves outside " + baseDirectory);
            }
        }
    }

    /** Indexes (in the torrent's own file order) of the files that don't exist on disk. Every
     * file is created when a torrent is added, so one that is absent later was removed by
     * something else - or the directory it lives in is not there at all, such as a disk that
     * isn't mounted. */
    public List<Integer> missingFiles() {
        List<Integer> missing = new ArrayList<>();
        for (int i = 0; i < slices.size(); i++) {
            if (!Files.isRegularFile(slices.get(i).path())) {
                missing.add(i);
            }
        }
        return missing;
    }

    /** Creates every file and its parent directories and sets each to its full length. Safe to
     * repeat: a file already at its length is left as it is, data included.
     *
     * <p>setLength pre-allocates (sparse on most filesystems) so writes at any offset are valid
     * immediately - blocks arrive out of order from different peers, not sequentially. Opens
     * its own short-lived RandomAccessFile rather than going through the pool - this runs
     * before there's anything worth caching, and has no reason to leave anything open
     * afterward. */
    public void allocate() throws IOException {
        for (FileSlice slice : slices) {
            Files.createDirectories(slice.path().getParent());
            try (RandomAccessFile raf = new RandomAccessFile(slice.path().toFile(), "rw")) {
                raf.setLength(slice.length());
            }
        }
    }

    public void write(long offset, byte[] data) throws IOException {
        int written = 0;
        long current = offset;
        while (written < data.length) {
            FileSlice slice = findSliceContaining(current);
            long withinFile = current - slice.startOffset();
            int available = (int) Math.min(slice.length() - withinFile, data.length - written);
            FileChannel channel = pool.acquire(slice.path());
            try {
                channel.write(ByteBuffer.wrap(data, written, available), withinFile);
            } finally {
                pool.release(slice.path());
            }
            written += available;
            current += available;
        }
    }

    public byte[] read(long offset, int length) throws IOException {
        byte[] result = new byte[length];
        int readSoFar = 0;
        long current = offset;
        while (readSoFar < length) {
            FileSlice slice = findSliceContaining(current);
            long withinFile = current - slice.startOffset();
            int toRead = (int) Math.min(slice.length() - withinFile, length - readSoFar);
            ByteBuffer buf = ByteBuffer.wrap(result, readSoFar, toRead);
            long filePosition = withinFile;
            FileChannel channel = pool.acquire(slice.path());
            try {
                while (buf.hasRemaining()) {
                    int n = channel.read(buf, filePosition);
                    if (n < 0) {
                        throw new IOException("Unexpected end of file in " + slice.path() + " at offset " + filePosition);
                    }
                    filePosition += n;
                }
            } finally {
                pool.release(slice.path());
            }
            readSoFar += toRead;
            current += toRead;
        }
        return result;
    }

    private FileSlice findSliceContaining(long offset) {
        for (FileSlice slice : slices) {
            if (offset >= slice.startOffset() && offset < slice.startOffset() + slice.length()) {
                return slice;
            }
        }
        throw new StorageException("Offset " + offset + " is outside the torrent's byte range");
    }

    /** Evicts this torrent's files from the shared pool, if idle - frees their slots/fds
     * immediately rather than waiting for some other torrent's access to trigger LRU
     * pressure (particularly worth doing before data is deleted, on some platforms an open
     * handle blocks deletion). Unlike the old design this replaces, this isn't "permanently
     * closed, no reopen path" (the exact bug design_docs/0030 fixed) - a read()/write() call
     * after this, which shouldn't happen once a session is closed but isn't unsafe if it did,
     * would simply reopen through the pool like any other cache miss. See design_docs/0047. */
    @Override
    public void close() {
        for (FileSlice slice : slices) {
            pool.evict(slice.path());
        }
    }

    private record FileSlice(long startOffset, long length, Path path) {
    }
}
