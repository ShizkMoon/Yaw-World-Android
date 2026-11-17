# tools/unidbg

unidbg 0.9.9 harness for the arm64 libraries of 运动世界校园 7.4.01
(`libswsport.so`, `libnetseckit-4.2.4.so`, `libdeepknow-lib.so`).
Runs a stock JDK 21 and the unidbg jars in `lib/`; no Android device, no Gradle.

## Layout

| Path | Purpose |
| --- | --- |
| `run.sh` | build + run driver (`build`, `swsport`, `netsec`, `deepknow`) |
| `src/SwsportEmu.java` | `SportJniUtils.getSecretKey(int)` for all 9 indexes |
| `src/NetsecEmu.java` | netease NetSecKit encrypt/decrypt channels + symbol probe |
| `src/NetsecJni.java` | `AbstractJni` with the Context/PackageManager/HashMap stubs both libs need |
| `src/NetsecDecryptLab.java` | four hypotheses for the empty response decrypt (prewarm, wrapped Context, double decrypt, s as AES-256) |
| `src/DeepknowEmu.java` | GeeTest GeeGuard `getExtraData` and `getPostParamForDeepknow` |
| `src/SignService.java` | resident signer: `libswsport` + `libnetseckit` in one VM, stdio line-JSON |
| `src/NetsecKeyTrace.java` | block-level trace of the channel 0 cipher: key, key schedule, every block in/out, context dump |
| `src/netsec-envelope-decrypt.py` | offline decrypt and verify of `d` from a trace log, an explicit key, or a sweep capture |
| `src/netsec-kdf-probe.py` | candidate key/IV sweep over the captured body (route A, negative) |
| `src/DeviceProfile.java` | fixed 20 field device profile the signer's plaintext is built from |
| `src/JniProbe.java` | generic `JNI_OnLoad` logger for an unregistered library |
| `src/GotDiag.java` | dumps PLT GOT slots (diagnostic for unresolved imports) |
| `lib/` | 16 runtime jars pulled by Maven (gitignored) |
| `logs/` | captured runs (gitignored) |

## Setup from scratch

```bash
cd tools/unidbg
# Maven distribution (dlcdn.apache.org serves a stub from this network, repo1 works)
curl -LO https://repo1.maven.org/maven2/org/apache/maven/apache-maven/3.9.9/apache-maven-3.9.9-bin.zip
unzip -q apache-maven-3.9.9-bin.zip
JAVA_HOME=/c/Users/Administrator/agent-src/tools/jdk21 \
  ./apache-maven-3.9.9/bin/mvn -q -B dependency:copy-dependencies -DoutputDirectory=lib -DincludeScope=runtime
```

`pom.xml` pins `com.github.zhkl0228:unidbg-android:0.9.9` and
`ch.qos.logback:logback-classic:1.5.18`. The resulting `lib/`:
`unidbg-android-0.9.9.jar`, `unidbg-api-0.9.9.jar`, `unicorn-1.0.15.jar`,
`capstone-3.1.8.jar`, `keystone-0.9.7.jar`, `jna-5.10.0.jar`,
`commons-codec-1.21.0.jar`, `commons-collections4-4.5.0.jar`,
`commons-io-2.21.0.jar`, `fastjson-1.2.83.jar`, `demumble-1.0.4.jar`,
`apk-parser-2.6.10.jar`, `native-lib-loader-2.3.5.jar`, `slf4j-api-2.0.16.jar`,
`logback-classic-1.5.18.jar`, `logback-core-1.5.18.jar`.

## Run

```bash
cd tools/unidbg
./run.sh swsport            # all indexes
./run.sh swsport 5          # single index
./run.sh netsec             # encrypt channels against ../../apk/base.apk
NETSEC_PROBE=1 ./run.sh netsec   # also call the 6 unprobed exports
./run.sh netsec-lab         # response decrypt experiments, results in logs/netsec-decrypt-lab.txt
./run.sh netsec-key-trace   # channel 0 cipher trace; body key/IV answer in analysis/dump/netsec-key-recovery.md
python src/netsec-envelope-decrypt.py --trace logs/netsec-key-trace.txt
./run.sh deepknow campus
```

Resident signer (one JSON object per line on stdin, one per line on stdout; the first
line is `{"ok":true,"op":"ready","saltLen":33}`). Protocol and measured output:
`analysis/findings/2026-11-17-runner-skeleton.md`.

```bash
cd tools/unidbg
printf '%s\n' '{"op":"secretKey","index":5}' '{"op":"shutdown"}' \
  | "$JAVA_HOME/bin/java" -cp 'out;lib/*;src' SignService
```

Raw equivalent (Windows `;` classpath separator, keep the quotes):

```bash
JAVA_HOME=/c/Users/Administrator/agent-src/tools/jdk21
"$JAVA_HOME/bin/javac" -encoding UTF-8 -cp 'lib/*' -d out src/*.java
"$JAVA_HOME/bin/java" -cp 'out;lib/*;src' SwsportEmu ../../analysis/libs/lib/arm64-v8a/libswsport.so 5
```

Expected:

```text
loaded libswsport.so base=0x12000000 size=0xc0000
getSecretKey(5) = "2slhe02lsfiwowlcixisla_sls-_slaor"
```

## Constraints baked into the harness

- `emulator.getMemory().setLibraryResolver(new AndroidResolver(23))` is mandatory.
  Without it every `DT_NEEDED` fails, `JUMP_SLOT` relocations keep the on-disk PLT0
  address `0x10020`, and the first `bl` into an import dies with
  `UC_ERR_FETCH_UNMAPPED address=0x10020`.
- unidbg does not translate host paths. The `IOResolver` in `NetsecEmu` maps the
  guest `/data/app/.../base.apk` to the host file handed in as `args[1]`.
  Constructing `new SimpleFileIO(oflags, new File(pathname), pathname)` with the
  guest path fails with `file not exists: \data\app\...\base.apk`.
- `libnetseckit` only registers its 14 natives when
  `com/netease/NetSecKit/poly/a.o` and `.p` both read 0; `NetsecJni.getStaticIntField`
  returns 0 for every `com/netease/NetSecKit/poly/*` field.
- `libnetseckit` validates the APK it is pointed at. A 2-file stub zip or a text
  file gives an empty `String` back; the real 331 MB `apk/base.apk` is required.

Details, symbol tables and blockers: `analysis/findings/2026-11-17-unidbg-progress.md`.
