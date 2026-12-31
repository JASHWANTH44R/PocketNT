/*
 * kalibox-extract: streaming tar / tar.gz / tar.xz rootfs extractor for non-root Android.
 *
 * Usage:
 *   libkaliextract.so <archive-path> <dest-dir> [--strip-top]
 *
 * Prints progress lines to stdout:
 *   P <files> <bytes_out> <bytes_in> <total_in>
 * And finishes with:
 *   DONE <files> <bytes_out>
 *
 * Designed specifically for Kali NetHunter ARM64 rootfs archives on Android:
 * - Streams directly through liblzma (XZ) or zlib (gzip) or raw tar without writing a huge .tar.
 * - Handles POSIX ustar, GNU longname ('L') / longlink ('K'), and PAX extended headers ('x').
 * - Strips leading "./" and optionally a single top-level directory (e.g. "kali-arm64/").
 * - Rejects path traversal ("..") and absolute paths escaping <dest-dir>.
 * - Skips device nodes, FIFOs, and sockets (PRoot binds /dev and runs unprivileged).
 * - Masks setuid/setgid bits on extracted files (non-root Android).
 * - Falls back to copying or relative symlinking when hardlinks fail across SELinux/FS limits.
 */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <lzma.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <unistd.h>
#include <zlib.h>

#define BLOCK_SIZE 512
#define IO_BUF_SIZE (1 << 16)

typedef enum {
    FMT_RAW = 0,
    FMT_XZ = 1,
    FMT_GZ = 2,
} ArchiveFmt;

typedef struct {
    FILE *fp;
    ArchiveFmt fmt;
    lzma_stream xz;
    z_stream gz;
    uint8_t inbuf[IO_BUF_SIZE];
    uint64_t bytes_in;
    uint64_t total_in;
    int eof;
} Reader;

typedef struct {
    char name[100];
    char mode[8];
    char uid[8];
    char gid[8];
    char size[12];
    char mtime[12];
    char chksum[8];
    char typeflag;
    char linkname[100];
    char magic[6];
    char version[2];
    char uname[32];
    char gname[32];
    char devmajor[8];
    char devminor[8];
    char prefix[155];
    char pad[12];
} TarHeader;

typedef struct {
    char *path;
    char *linkpath;
    uint64_t size;
    int has_size;
} PaxMeta;

static uint64_t parse_octal(const char *s, size_t n) {
    if (n > 0 && ((unsigned char)s[0] & 0x80)) {
        /* GNU base-256 encoding */
        uint64_t v = (unsigned char)s[0] & 0x7f;
        for (size_t i = 1; i < n; i++) {
            v = (v << 8) | (unsigned char)s[i];
        }
        return v;
    }
    uint64_t v = 0;
    size_t i = 0;
    while (i < n && (s[i] == ' ' || s[i] == '\0')) i++;
    for (; i < n && s[i] >= '0' && s[i] <= '7'; i++) {
        v = (v << 3) + (uint64_t)(s[i] - '0');
    }
    return v;
}

static int is_zero_block(const uint8_t *buf) {
    for (int i = 0; i < BLOCK_SIZE; i++) {
        if (buf[i] != 0) return 0;
    }
    return 1;
}

static int reader_open(Reader *r, const char *path) {
    memset(r, 0, sizeof(*r));
    r->fp = fopen(path, "rb");
    if (!r->fp) {
        fprintf(stderr, "open %s: %s\n", path, strerror(errno));
        return -1;
    }
    struct stat st;
    if (fstat(fileno(r->fp), &st) == 0 && st.st_size > 0) {
        r->total_in = (uint64_t)st.st_size;
    }

    uint8_t magic[6] = {0};
    size_t n = fread(magic, 1, sizeof(magic), r->fp);
    fseeko(r->fp, 0, SEEK_SET);

    if (n >= 6 && magic[0] == 0xFD && magic[1] == '7' && magic[2] == 'z' &&
        magic[3] == 'X' && magic[4] == 'Z' && magic[5] == 0x00) {
        r->fmt = FMT_XZ;
        r->xz = (lzma_stream)LZMA_STREAM_INIT;
        lzma_ret ret = lzma_stream_decoder(&r->xz, UINT64_MAX, LZMA_CONCATENATED);
        if (ret != LZMA_OK) {
            fprintf(stderr, "lzma_stream_decoder failed: %d\n", ret);
            fclose(r->fp);
            return -1;
        }
    } else if (n >= 2 && magic[0] == 0x1F && magic[1] == 0x8B) {
        r->fmt = FMT_GZ;
        if (inflateInit2(&r->gz, 16 + MAX_WBITS) != Z_OK) {
            fprintf(stderr, "inflateInit2 failed\n");
            fclose(r->fp);
            return -1;
        }
    } else {
        r->fmt = FMT_RAW;
    }
    return 0;
}

static void reader_close(Reader *r) {
    if (r->fmt == FMT_XZ) lzma_end(&r->xz);
    else if (r->fmt == FMT_GZ) inflateEnd(&r->gz);
    if (r->fp) fclose(r->fp);
}

static ssize_t reader_read(Reader *r, uint8_t *out, size_t len) {
    if (r->eof) return 0;
    if (r->fmt == FMT_RAW) {
        size_t n = fread(out, 1, len, r->fp);
        r->bytes_in += n;
        if (n == 0) {
            if (ferror(r->fp)) return -1;
            r->eof = 1;
        }
        return (ssize_t)n;
    }

    size_t produced = 0;
    while (produced < len) {
        if (r->fmt == FMT_XZ) {
            if (r->xz.avail_in == 0 && !feof(r->fp)) {
                size_t got = fread(r->inbuf, 1, sizeof(r->inbuf), r->fp);
                if (ferror(r->fp)) return -1;
                r->bytes_in += got;
                r->xz.next_in = r->inbuf;
                r->xz.avail_in = got;
            }
            r->xz.next_out = out + produced;
            r->xz.avail_out = len - produced;
            lzma_action action = feof(r->fp) ? LZMA_FINISH : LZMA_RUN;
            lzma_ret ret = lzma_code(&r->xz, action);
            produced = len - r->xz.avail_out;
            if (ret == LZMA_STREAM_END) {
                r->eof = 1;
                break;
            }
            if (ret != LZMA_OK && ret != LZMA_BUF_ERROR) {
                fprintf(stderr, "lzma_code error: %d\n", ret);
                return -1;
            }
            if (ret == LZMA_BUF_ERROR && feof(r->fp) && r->xz.avail_in == 0) {
                fprintf(stderr, "truncated xz stream\n");
                return -1;
            }
        } else {
            if (r->gz.avail_in == 0 && !feof(r->fp)) {
                size_t got = fread(r->inbuf, 1, sizeof(r->inbuf), r->fp);
                if (ferror(r->fp)) return -1;
                r->bytes_in += got;
                r->gz.next_in = r->inbuf;
                r->gz.avail_in = (uInt)got;
            }
            r->gz.next_out = out + produced;
            r->gz.avail_out = (uInt)(len - produced);
            int ret = inflate(&r->gz, Z_NO_FLUSH);
            produced = len - r->gz.avail_out;
            if (ret == Z_STREAM_END) {
                r->eof = 1;
                break;
            }
            if (ret != Z_OK && ret != Z_BUF_ERROR) {
                fprintf(stderr, "gzip inflate error: %d\n", ret);
                return -1;
            }
            if (ret == Z_BUF_ERROR && feof(r->fp) && r->gz.avail_in == 0) {
                fprintf(stderr, "truncated gzip stream\n");
                return -1;
            }
        }
    }
    return (ssize_t)produced;
}

static int read_exact(Reader *r, uint8_t *out, size_t len) {
    size_t got = 0;
    while (got < len) {
        ssize_t n = reader_read(r, out + got, len - got);
        if (n < 0) return -1;
        if (n == 0) return (got == 0) ? 0 : -1;
        got += (size_t)n;
    }
    return 1;
}

static int skip_bytes(Reader *r, uint64_t n) {
    uint8_t buf[IO_BUF_SIZE];
    while (n > 0) {
        size_t chunk = n > sizeof(buf) ? sizeof(buf) : (size_t)n;
        if (read_exact(r, buf, chunk) != 1) return -1;
        n -= chunk;
    }
    return 0;
}

static char *read_meta_string(Reader *r, uint64_t size) {
    if (size > 1024 * 1024) return NULL;
    char *s = malloc((size_t)size + 1);
    if (!s) return NULL;
    if (size > 0 && read_exact(r, (uint8_t *)s, (size_t)size) != 1) {
        free(s);
        return NULL;
    }
    s[size] = '\0';
    size_t pad = (BLOCK_SIZE - (size_t)(size % BLOCK_SIZE)) % BLOCK_SIZE;
    if (pad > 0 && skip_bytes(r, pad) != 0) {
        free(s);
        return NULL;
    }
    /* Strip trailing NULs/newlines for GNU longname compatibility. */
    while (size > 0 && (s[size - 1] == '\0' || s[size - 1] == '\n')) s[--size] = '\0';
    return s;
}

static void parse_pax(const char *data, size_t len, PaxMeta *pax) {
    size_t pos = 0;
    while (pos < len) {
        size_t rec_len = 0;
        size_t start = pos;
        while (pos < len && data[pos] >= '0' && data[pos] <= '9') {
            rec_len = rec_len * 10 + (size_t)(data[pos] - '0');
            pos++;
        }
        if (pos >= len || data[pos] != ' ' || rec_len == 0 || start + rec_len > len) break;
        size_t kv_start = pos + 1;
        size_t kv_end = start + rec_len;
        if (kv_end > kv_start && data[kv_end - 1] == '\n') kv_end--;
        const char *eq = memchr(data + kv_start, '=', kv_end - kv_start);
        if (eq) {
            size_t klen = (size_t)(eq - (data + kv_start));
            const char *val = eq + 1;
            size_t vlen = (size_t)((data + kv_end) - val);
            if (klen == 4 && memcmp(data + kv_start, "path", 4) == 0) {
                free(pax->path);
                pax->path = strndup(val, vlen);
            } else if (klen == 8 && memcmp(data + kv_start, "linkpath", 8) == 0) {
                free(pax->linkpath);
                pax->linkpath = strndup(val, vlen);
            } else if (klen == 4 && memcmp(data + kv_start, "size", 4) == 0) {
                char tmp[64];
                if (vlen < sizeof(tmp)) {
                    memcpy(tmp, val, vlen);
                    tmp[vlen] = '\0';
                    pax->size = strtoull(tmp, NULL, 10);
                    pax->has_size = 1;
                }
            }
        }
        pos = start + rec_len;
    }
}

static void pax_reset(PaxMeta *p) {
    free(p->path);
    free(p->linkpath);
    memset(p, 0, sizeof(*p));
}

static int mkdir_p(const char *path, mode_t mode) {
    char tmp[PATH_MAX];
    size_t len = strlen(path);
    if (len == 0 || len >= sizeof(tmp)) return -1;
    memcpy(tmp, path, len + 1);
    while (len > 1 && tmp[len - 1] == '/') tmp[--len] = '\0';
    for (char *p = tmp + 1; *p; p++) {
        if (*p == '/') {
            *p = '\0';
            if (mkdir(tmp, mode) != 0 && errno != EEXIST) {
                /* ignore if already directory or symlink */
                struct stat st;
                if (lstat(tmp, &st) != 0) return -1;
            }
            *p = '/';
        }
    }
    if (mkdir(tmp, mode) != 0 && errno != EEXIST) {
        struct stat st;
        if (lstat(tmp, &st) != 0) return -1;
    }
    return 0;
}

static int mkdir_parents(const char *path) {
    char tmp[PATH_MAX];
    size_t len = strlen(path);
    if (len == 0 || len >= sizeof(tmp)) return -1;
    memcpy(tmp, path, len + 1);
    char *slash = strrchr(tmp, '/');
    if (!slash || slash == tmp) return 0;
    *slash = '\0';
    return mkdir_p(tmp, 0755);
}

/* Normalizes a tar path into a safe relative path, stripping "./" and optional top dir. */
static int normalize_relpath(const char *in, int strip_top, char *out, size_t out_sz) {
    while (*in == '/') in++;
    while (in[0] == '.' && in[1] == '/') {
        in += 2;
        while (*in == '/') in++;
    }
    if (strip_top) {
        const char *slash = strchr(in, '/');
        if (!slash) {
            out[0] = '\0';
            return 0;
        }
        in = slash + 1;
        while (*in == '/') in++;
    }
    if (in[0] == '\0' || strcmp(in, ".") == 0) {
        out[0] = '\0';
        return 0;
    }

    char parts[PATH_MAX];
    size_t plen = 0;
    const char *p = in;
    while (*p) {
        while (*p == '/') p++;
        if (!*p) break;
        const char *start = p;
        while (*p && *p != '/') p++;
        size_t slen = (size_t)(p - start);
        if (slen == 1 && start[0] == '.') continue;
        if (slen == 2 && start[0] == '.' && start[1] == '.') {
            return -1; /* Reject path traversal */
        }
        if (plen > 0) {
            if (plen + 1 >= sizeof(parts)) return -1;
            parts[plen++] = '/';
        }
        if (plen + slen >= sizeof(parts)) return -1;
        memcpy(parts + plen, start, slen);
        plen += slen;
    }
    if (plen >= out_sz) return -1;
    memcpy(out, parts, plen);
    out[plen] = '\0';
    return 0;
}

static int copy_file(const char *src, const char *dst) {
    int in = open(src, O_RDONLY);
    if (in < 0) return -1;
    struct stat st;
    if (fstat(in, &st) != 0) {
        close(in);
        return -1;
    }
    unlink(dst);
    int out = open(dst, O_WRONLY | O_CREAT | O_TRUNC, (st.st_mode & 0777) | 0600);
    if (out < 0) {
        close(in);
        return -1;
    }
    uint8_t buf[IO_BUF_SIZE];
    ssize_t n;
    while ((n = read(in, buf, sizeof(buf))) > 0) {
        ssize_t off = 0;
        while (off < n) {
            ssize_t w = write(out, buf + off, (size_t)(n - off));
            if (w < 0) {
                close(in);
                close(out);
                return -1;
            }
            off += w;
        }
    }
    close(in);
    close(out);
    chmod(dst, st.st_mode & 0777);
    return n < 0 ? -1 : 0;
}

static void safe_chmod(const char *path, mode_t mode) {
    /* Mask suid/sgid on non-root Android; ensure owner read/write for dirs/files so cleanup works. */
    mode &= 0777;
    struct stat st;
    if (lstat(path, &st) == 0 && S_ISLNK(st.st_mode)) return;
    if (S_ISDIR(st.st_mode)) mode |= 0700;
    else mode |= 0600;
    chmod(path, mode);
}

int main(int argc, char **argv) {
    if (argc < 3) {
        fprintf(stderr, "usage: %s <archive> <dest-dir> [--strip-top]\n", argv[0]);
        return 2;
    }
    const char *archive = argv[1];
    const char *dest = argv[2];
    int strip_top = 0;
    for (int i = 3; i < argc; i++) {
        if (strcmp(argv[i], "--strip-top") == 0) strip_top = 1;
    }

    if (mkdir_p(dest, 0755) != 0) {
        fprintf(stderr, "mkdir %s: %s\n", dest, strerror(errno));
        return 1;
    }

    Reader r;
    if (reader_open(&r, archive) != 0) return 1;

    uint64_t files = 0, bytes_out = 0, last_report = 0;
    char *gnu_longname = NULL;
    char *gnu_longlink = NULL;
    PaxMeta pax = {0};
    int rc = 0;

    uint8_t block[BLOCK_SIZE];
    uint8_t io[IO_BUF_SIZE];

    while (1) {
        int st = read_exact(&r, block, BLOCK_SIZE);
        if (st == 0) break;
        if (st < 0) {
            fprintf(stderr, "unexpected EOF reading tar header\n");
            rc = 1;
            break;
        }
        if (is_zero_block(block)) break;

        const TarHeader *h = (const TarHeader *)block;
        uint64_t size = pax.has_size ? pax.size : parse_octal(h->size, sizeof(h->size));
        mode_t mode = (mode_t)parse_octal(h->mode, sizeof(h->mode));
        char type = h->typeflag;

        if (type == 'L') {
            free(gnu_longname);
            gnu_longname = read_meta_string(&r, size);
            if (!gnu_longname) { rc = 1; break; }
            continue;
        }
        if (type == 'K') {
            free(gnu_longlink);
            gnu_longlink = read_meta_string(&r, size);
            if (!gnu_longlink) { rc = 1; break; }
            continue;
        }
        if (type == 'x') {
            char *pdata = read_meta_string(&r, size);
            if (!pdata) { rc = 1; break; }
            parse_pax(pdata, strlen(pdata), &pax);
            free(pdata);
            continue;
        }
        if (type == 'g') {
            if (skip_bytes(&r, (size + BLOCK_SIZE - 1) & ~(uint64_t)(BLOCK_SIZE - 1)) != 0) { rc = 1; break; }
            continue;
        }

        char namebuf[PATH_MAX];
        if (pax.path) {
            snprintf(namebuf, sizeof(namebuf), "%s", pax.path);
        } else if (gnu_longname) {
            snprintf(namebuf, sizeof(namebuf), "%s", gnu_longname);
        } else if (h->prefix[0] && memcmp(h->magic, "ustar", 5) == 0) {
            snprintf(namebuf, sizeof(namebuf), "%.155s/%.100s", h->prefix, h->name);
        } else {
            snprintf(namebuf, sizeof(namebuf), "%.100s", h->name);
        }

        char linkbuf[PATH_MAX];
        if (pax.linkpath) {
            snprintf(linkbuf, sizeof(linkbuf), "%s", pax.linkpath);
        } else if (gnu_longlink) {
            snprintf(linkbuf, sizeof(linkbuf), "%s", gnu_longlink);
        } else {
            snprintf(linkbuf, sizeof(linkbuf), "%.100s", h->linkname);
        }

        free(gnu_longname); gnu_longname = NULL;
        free(gnu_longlink); gnu_longlink = NULL;
        pax_reset(&pax);

        char rel[PATH_MAX];
        if (normalize_relpath(namebuf, strip_top, rel, sizeof(rel)) != 0) {
            fprintf(stderr, "skipping unsafe path: %s\n", namebuf);
            if (skip_bytes(&r, (size + BLOCK_SIZE - 1) & ~(uint64_t)(BLOCK_SIZE - 1)) != 0) { rc = 1; break; }
            continue;
        }

        uint64_t padded = (size + BLOCK_SIZE - 1) & ~(uint64_t)(BLOCK_SIZE - 1);
        /* Skip empty root or device nodes (PRoot handles /dev). */
        if (rel[0] == '\0' || strncmp(rel, "dev/", 4) == 0 || strcmp(rel, "dev") == 0) {
            if (strcmp(rel, "dev") == 0 && type == '5') {
                char dpath[PATH_MAX];
                snprintf(dpath, sizeof(dpath), "%s/dev", dest);
                mkdir_p(dpath, 0755);
            }
            if (skip_bytes(&r, padded) != 0) { rc = 1; break; }
            continue;
        }

        char full[PATH_MAX];
        if (snprintf(full, sizeof(full), "%s/%s", dest, rel) >= (int)sizeof(full)) {
            fprintf(stderr, "path too long: %s\n", rel);
            if (skip_bytes(&r, padded) != 0) { rc = 1; break; }
            continue;
        }

        if (type == '5') {
            if (mkdir_p(full, 0755) == 0) safe_chmod(full, mode ? mode : 0755);
            if (skip_bytes(&r, padded) != 0) { rc = 1; break; }
        } else if (type == '2') {
            if (mkdir_parents(full) == 0) {
                unlink(full);
                if (symlink(linkbuf, full) != 0) {
                    fprintf(stderr, "symlink %s -> %s: %s\n", rel, linkbuf, strerror(errno));
                }
            }
            if (skip_bytes(&r, padded) != 0) { rc = 1; break; }
        } else if (type == '1') {
            char lrel[PATH_MAX];
            if (normalize_relpath(linkbuf, strip_top, lrel, sizeof(lrel)) == 0 && lrel[0] != '\0') {
                char target[PATH_MAX];
                if (snprintf(target, sizeof(target), "%s/%s", dest, lrel) >= (int)sizeof(target)) {
                    fprintf(stderr, "hardlink target too long: %s\n", lrel);
                } else if (mkdir_parents(full) == 0) {
                    unlink(full);
                    if (link(target, full) != 0) {
                        if (copy_file(target, full) != 0) {
                            fprintf(stderr, "hardlink/copy %s -> %s: %s\n", rel, lrel, strerror(errno));
                        }
                    }
                }
            }
            if (skip_bytes(&r, padded) != 0) { rc = 1; break; }
        } else if (type == '0' || type == '\0' || type == '7') {
            if (mkdir_parents(full) != 0) {
                fprintf(stderr, "mkdir parent for %s failed\n", rel);
                if (skip_bytes(&r, padded) != 0) { rc = 1; break; }
                continue;
            }
            unlink(full);
            int fd = open(full, O_WRONLY | O_CREAT | O_TRUNC, 0600);
            if (fd < 0) {
                fprintf(stderr, "create %s: %s\n", rel, strerror(errno));
                if (skip_bytes(&r, padded) != 0) { rc = 1; break; }
                continue;
            }
            uint64_t rem = size;
            while (rem > 0) {
                size_t chunk = rem > sizeof(io) ? sizeof(io) : (size_t)rem;
                if (read_exact(&r, io, chunk) != 1) {
                    fprintf(stderr, "read data for %s failed\n", rel);
                    close(fd);
                    rc = 1;
                    break;
                }
                size_t off = 0;
                while (off < chunk) {
                    ssize_t w = write(fd, io + off, chunk - off);
                    if (w < 0) {
                        fprintf(stderr, "write %s: %s\n", rel, strerror(errno));
                        close(fd);
                        rc = 1;
                        break;
                    }
                    off += (size_t)w;
                }
                if (rc) break;
                rem -= chunk;
                bytes_out += chunk;
            }
            close(fd);
            if (rc) break;
            safe_chmod(full, mode ? mode : 0644);
            size_t pad = (size_t)(padded - size);
            if (pad > 0 && skip_bytes(&r, pad) != 0) { rc = 1; break; }
        } else {
            /* Skip char/block devs, FIFOs, sockets, and unknown metadata types. */
            if (skip_bytes(&r, padded) != 0) { rc = 1; break; }
        }

        files++;
        if (files - last_report >= 200 || (r.bytes_in > 0 && files % 50 == 0)) {
            printf("P %llu %llu %llu %llu\n",
                   (unsigned long long)files,
                   (unsigned long long)bytes_out,
                   (unsigned long long)r.bytes_in,
                   (unsigned long long)r.total_in);
            fflush(stdout);
            last_report = files;
        }
    }

    free(gnu_longname);
    free(gnu_longlink);
    pax_reset(&pax);
    reader_close(&r);

    if (rc == 0) {
        printf("DONE %llu %llu\n", (unsigned long long)files, (unsigned long long)bytes_out);
        fflush(stdout);
    }
    return rc;
}
