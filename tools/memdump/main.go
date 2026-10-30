//go:build linux
//go:policy authorized-lab

// memdump scans the readable regions of a process (by pid) and carves
// dex / cdex images. Unlike the first-generation scanner it also accepts
// the shell's "magic-stripped" dex form (header starts with "038\0"),
// and it can report which carved images contain given strings.
package main

import (
	"bytes"
	"encoding/binary"
	"fmt"
	"hash/adler32"
	"io"
	"os"
	"strconv"
	"strings"
)

const chunkSize = 1 << 20

func main() {
	var (
		pidArg    int
		outDir    string
		find      []string
		minSize   uint32 = 0x70
		listOnly  bool
	)
	args := os.Args[1:]
	if len(args) < 2 {
		fmt.Fprintf(os.Stderr, "usage: memdump [--find STR]... [--min N] [--list] <pid> <outdir>\n")
		os.Exit(2)
	}
	for len(args) > 0 && strings.HasPrefix(args[0], "--") {
		switch args[0] {
		case "--find":
			find = append(find, args[1]); args = args[2:]
		case "--min":
			n, _ := strconv.ParseUint(args[1], 0, 32); minSize = uint32(n); args = args[2:]
		case "--list":
			listOnly = true; args = args[1:]
		default:
			fmt.Fprintf(os.Stderr, "bad flag %s\n", args[0]); os.Exit(2)
		}
	}
	pidArg, _ = strconv.Atoi(args[0])
	outDir = args[1]
	_ = os.MkdirAll(outDir, 0o755)

	mapsData, err := os.ReadFile(fmt.Sprintf("/proc/%d/maps", pidArg))
	if err != nil { fmt.Fprintln(os.Stderr, err); os.Exit(1) }
	mem, err := os.Open(fmt.Sprintf("/proc/%d/mem", pidArg))
	if err != nil { fmt.Fprintln(os.Stderr, err); os.Exit(1) }
	defer mem.Close()

	type region struct{ start, end uint64; perm, path string }
	var regs []region
	for _, line := range strings.Split(string(mapsData), "\n") {
		f := strings.Fields(line)
		if len(f) < 2 { continue }
		b := strings.SplitN(f[0], "-", 2)
		s, e := parseU(b[0]), parseU(b[1])
		if e <= s || !strings.HasPrefix(f[1], "r") { continue }
		p := ""
		if len(f) >= 6 { p = f[5] }
		regs = append(regs, region{s, e, f[1], p})
	}

	buf := make([]byte, chunkSize+64)
	carved := 0
	seen := map[uint32]bool{}
	for _, r := range regs {
		if !listOnly && strings.Contains(r.path, "base.apk") { continue }
		for addr := r.start; addr < r.end; {
			want := r.end - addr
			if want > chunkSize { want = chunkSize }
			n, rerr := mem.ReadAt(buf[:want], int64(addr))
			if n <= 0 { addr += want; continue }
			if rerr != nil && rerr != io.EOF { addr += want; continue }
			for i := 0; i+8 <= n; i++ {
				kind := 0
				if string(buf[i:i+4]) == "dex\n" { kind = 1 } else if string(buf[i:i+4]) == "cdex" { kind = 2 } else if isStripped(buf[i:]) { kind = 3 }
				if kind == 0 { continue }
				at := addr + uint64(i)
				hdrOff := 0
				if kind == 3 { hdrOff = -4 } // "038\0" starts at checksum-4
				base := int(i) + hdrOff
				if base < 0 || n-base < 0x70 { continue }
				hs := binary.LittleEndian.Uint32(buf[base+0x24:])
				en := binary.LittleEndian.Uint32(buf[base+0x28:])
				if hs != 0x70 || en != 0x12345678 { continue }
				size := binary.LittleEndian.Uint32(buf[base+0x20:])
				if size < minSize || size > 512<<20 { continue }
				if at+uint64(size)-uint64(hdrOff) > r.end { continue }
				var blob []byte
				if kind == 3 {
					// magic-stripped: bytes from at cover checksum..end (size-4 bytes)
					body := make([]byte, size-4)
					if _, err := mem.ReadAt(body, int64(at)); err != nil && err != io.EOF {
						continue
					}
					blob = append([]byte("dex\n"), body...)
				} else {
					blob = make([]byte, size)
					if _, err := mem.ReadAt(blob, int64(at)); err != nil && err != io.EOF {
						continue
					}
				}
				if len(blob) < 8 { continue }
				want := binary.LittleEndian.Uint32(blob[8:12])
				if adler32.Checksum(blob[12:]) != want { continue }
				key := crc32sum(blob)
				if seen[key] { i += 0x70; continue }
				hits := 0
				for _, s := range find { if bytes.Contains(blob, []byte(s)) { hits++ } }
				fmt.Printf("carved addr=0x%x size=%d ver=%s class_defs=%d find_hits=%d/%d path=%q\n",
					at, len(blob), string(blob[4:7]), binary.LittleEndian.Uint32(blob[0x60:]), hits, len(find), r.path)
				if !listOnly {
					seen[key] = true
					p := fmt.Sprintf("%s/carve_%x_%s.dex", outDir, at, string(blob[4:7]))
					os.WriteFile(p, blob, 0o644)
					carved++
				}
				i += 0x70
			}
			addr += uint64(n)
		}
	}
	fmt.Printf("total_carved=%d\n", carved)
}

func isStripped(b []byte) bool {
	if len(b) < 4 { return false }
	return b[0] >= '0' && b[0] <= '9' && b[1] >= '0' && b[1] <= '9' && b[2] >= '0' && b[2] <= '9' && b[3] == 0
}

func parseU(s string) uint64 { v, _ := strconv.ParseUint(s, 16, 64); return v }

func crc32sum(b []byte) uint32 {
	var h uint32 = 2166136261
	for _, c := range b[:min(len(b), 1<<20)] { h ^= uint32(c); h *= 16777619 }
	return h
}
func min(a, b int) int { if a < b { return a }; return b }
