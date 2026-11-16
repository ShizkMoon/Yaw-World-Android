#!/system/bin/sh
# Print the first 16 bytes of every anonymous rw-p segment of a process.
# Usage: scan-anon.sh <pid>
# mksh arithmetic is 32-bit, so the page number is handed to dd as a hex
# literal: stripping the last three hex digits of a page-aligned address is
# the same as dividing by 4096.
PID="$1"
[ -z "$PID" ] && { echo "usage: $0 <pid>" >&2; exit 1; }
grep ' rw-p 00000000 00:00 0' /proc/$PID/maps | while read -r range perms off dev ino; do
  start=${range%-*}
  pageno=0x${start%???}
  hdr=$(dd if=/proc/$PID/mem bs=4096 skip=$pageno count=1 2>/dev/null | head -c 16 | od -An -tx1 | tr -d ' \n')
  echo "$range $hdr"
done
