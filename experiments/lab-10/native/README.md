# Linux file primitive probe

`safe_files.c` is the small JNI capability adapter used by LAB-10, not a production
secret store. It requires Linux `renameat2(RENAME_NOREPLACE)`, POSIX directory fds,
`openat`/`fstat`/`fstatat`/`unlinkat`, `fsync`, libc `explicit_bzero`, and Java 25 JNI.
No JNA, remote service, key management service, fallback move or copy is used.

Build with a trusted installed JDK and compiler:

```sh
gcc -shared -fPIC -O2 -Wall -Wextra -Werror \
  -I"$LAB10_JDK/include" -I"$LAB10_JDK/include/linux" \
  experiments/lab-10/native/safe_files.c -o "$LAB10_BUILD/liblab10files.so"
```

Run Java with `--enable-native-access=ALL-UNNAMED` and
`-Djava.library.path="$LAB10_BUILD"`. The Java entry point is `lab10.SafeFiles`.
The directory must already exist. The adapter does not silently create a store,
master, database record, business permission, or lock.

The adapter pins every directory component from `/` to the selected directory,
opens components with `O_DIRECTORY|O_NOFOLLOW`, and rechecks descriptor/name
identity and permission metadata. The final directory must be owned by the current
ordinary UID and mode 0700. Ancestors must not be group/other writable. Ancestor
ownership is pinned, not independently authenticated: trust in the assigned task
namespace and its ancestor owners remains an explicit prerequisite. This probe
supports ASCII root paths only, at most 64 directory components. Relative and
noncanonical references fail. No deployment-wide trust or mount attestation is
claimed.

File access uses relative directory descriptors, `O_NOFOLLOW|O_NONBLOCK`, actual
`fstat` type/uid/mode/nlink/size checks and pre/post name-to-descriptor association.
Files must be ordinary, current UID, mode 0600, single link and bounded at 65536
bytes. Creation is `O_CREAT|O_EXCL` with 0600 from the start. Publication fully
writes and syncs the temporary file, rereads its exact descriptor, checks byte
identity to the caller's authenticated input, calls no-replace rename, syncs the
exact parent, and safely rereads the target. The caller additionally authenticates
that target with its expected cryptographic identity. Failed attempts are retained;
there is no orphan adoption or automatic cleanup. Recovery `syncAndRead` syncs the
opened file and pinned parent again. Deletion checks the opened object, unlinks the
exact name, syncs the parent and proves `ENOENT` in the same pinned directory;
already-absent recovery performs the same parent sync and safe absence check.
`proveAbsent` performs no unlink: it requires actual `ENOENT`, syncs the pinned
parent and verifies `ENOENT` again. Existing objects and path/permission errors
are not interpreted as absence.

All native operations require the caller's bounded storage mutex. All writers
must belong to the single process authorized by the original lifetime FileLock.
A separate descriptor to the **lock file itself must never be opened/closed** while
that lifetime lock is held: the actual Linux/JDK counterexample in FileProbe shows
closing an alias channel releases OS exclusion while `FileLock.isValid()` remains
true. Keep the fixed lock inode and a sole dedicated channel; do not unlink,
replace, read using another channel, or use `isValid` as independent proof.

Directory permissions and the unique authorized writer are part of the guarantee.
There is no claim of safety against an arbitrary malicious same-UID/root process
mutating namespace entries between every check and use. In particular Linux
`unlinkat` is name based: its final identity check and unlink are not one atomic
conditional-unlink syscall. The deterministic replacement probe proves detection
of the injected replacement, not all possible same-UID adversarial schedules.
Business disable/delete closure and old database writer fencing remain necessary.

Test-only hooks are null by default. The read hook fires after an actual file
open; the publication hook fires at actual phases 1–5 (write, file fsync, rename,
parent fsync, target readback). The optional halt argument calls native `_exit`
only when that phase has really been reached, prints only its number and retains
files. This is process-crash evidence, not device failure or power-loss evidence.
Successful `fsync` calls on this overlay filesystem prove syscall availability,
not underlying physical durability, hardware behavior, or another deployment OS.

Maintenance cost: a reviewed native build per supported OS/architecture/libc,
explicit native access, syscall/permission compatibility tests, native memory and
fd error review, and future deployment fault validation. Unsupported primitives
fail closed; there is no portable pure-JDK security equivalence assertion.
