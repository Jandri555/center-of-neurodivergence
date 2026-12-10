#!/usr/bin/env python3
"""Port the sole rejected hunk of the pinned Android vendor patch to 21.0.13.1.

The vendor patch was written for 21.0.1. On OpenJDK 21.0.13.1, the NIO
dispatcher gained Linux statx fields between the function pointers, so the
vendor hunk adding Android fallbacks no longer applies. This script removes
THAT hunk only and generates a new patch against the exact security tag.
No failing hunks are ignored; patch --batch and .rej checks remain mandatory.
"""
from pathlib import Path
import difflib
import re
import sys

if len(sys.argv) != 2:
    raise SystemExit("usage: rebase_vendor_jdk21_0_13_1.py <vendor checkout>")
vendor = Path(sys.argv[1])
patchdir = vendor / "patches/jre_21/android"
original_patch = patchdir / "00_vendor_android.diff"
source_path = "src/java.base/unix/native/libnio/fs/UnixNativeDispatcher.c"
source = vendor / "openjdk-21" / source_path
if not original_patch.is_file() or not source.is_file():
    raise SystemExit("The pinned Android vendor patch or security-updated source is absent")

text = original_patch.read_text()
# Exactly one failed hunk confirmed in GitHub CI (2026-12-10). Keep all
# remaining Android adaptations intact and fail if the vendor patch changes.
rejected_hunk = (
    r"(?ms)^@@ -149,10 \+150,46 @@.*?(?=^@@ -272,6 \+309,9 @@)"
)
updated, count = re.subn(rejected_hunk, "", text)
if count != 1:
    raise SystemExit(f"Unexpected NIO dispatcher patch structure ({count} matches)")
original_patch.write_text(updated)

upstream = source.read_text()
changed = upstream
old = "static futimesat_func* my_futimesat_func = NULL;\n"
addition = "static utimensat_func* my_utimensat_func = NULL;\n"
if changed.count(old) != 1 or addition in changed:
    raise SystemExit("Unexpected OpenJDK NIO function-pointer declarations")
changed = changed.replace(old, old + addition)

anchor = """#if defined(__linux__)
static statx_func* my_statx_func = NULL;
#endif

/**
 * fstatat missing from glibc on Linux.
 */"""
fallback = """#ifdef __ANDROID__
/* Android API 21 lacks the reentrant group lookup functions used by
 * UnixNativeDispatcher; supply the compatibility shims from the vendor patch. */
int getgrgid_r(gid_t gid, struct group* grp, char* buf, size_t buflen, struct group** result) {
    *result = NULL;
    errno = 0;
    grp = getgrgid(gid);
    if (grp == NULL) return errno;
    *result = grp;
    return 0;
}

int getgrnam_r(const char *name, struct group* grp, char* buf, size_t buflen, struct group** result) {
    *result = NULL;
    errno = 0;
    grp = getgrnam(name);
    if (grp == NULL) return errno;
    *result = grp;
    return 0;
}
#endif

"""
if changed.count(anchor) != 1:
    raise SystemExit("Unexpected OpenJDK 21.0.13.1 NIO statx context")
changed = changed.replace(anchor, anchor.replace("/**\n * fstatat", fallback + "/**\n * fstatat"))

filename = patchdir / "01_vendor_android_nio_21_0_13_1.diff"
diff = list(difflib.unified_diff(
    upstream.splitlines(keepends=True),
    changed.splitlines(keepends=True),
    fromfile="a/" + source_path,
    tofile="b/" + source_path
))
if not diff:
    raise SystemExit("NIO compatibility patch would be empty")
filename.write_text("diff --git a/" + source_path + " b/" + source_path + "\n"
                    + "".join(diff))
print("Ported exactly one outdated vendor NIO dispatcher hunk to OpenJDK 21.0.13.1")
print("Generated:", filename)
