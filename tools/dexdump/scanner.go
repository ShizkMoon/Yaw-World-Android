//go:build linux

// scanner walks /proc/<pid>/mem of a running Android app and carves
// dex/cdex images that are still resident in memory.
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

type region struct {
	start uint64
	end   uint64
	perm  string
}

func parseMaps(pid int) ([]region, error) {
	data, err := os.ReadFile(fmt.Sprintf("/proc/%d/maps", pid))
	if err != nil {
		return nil, err
	}
	var out []region
	for _, line := range strings.Split(string(data), "\n") {
		if line == "" {
			continue
		}
		fields := strings.Fields(line)
		if len(fields) < 2 {
			continue
		}
		bounds := strings.SplitN(fields[0], "-", 2)
		if len(bounds) != 2 {
			continue
		}
		start, err1 := strconv.ParseUint(bounds[0], 16, 64)
		end, err2 := strconv.ParseUint(bounds[1], 16, 64)
		if err1 != nil || err2 != nil || end <= start {
			continue
		}
		out = append(out, region{start: start, end: end, perm: fields[1]})
	}
	return out, nil
}

func readAt(f *os.File, addr uint64, buf []byte) (int, error) {
	return f.ReadAt(buf, int64(addr))
}

func isDexMagic(b []byte) (kind int, version string) {
	if len(b) < 8 {
		return 0, ""
	}
	if string(b[:4]) == "dex\n" && b[4] >= '0' && b[4] <= '9' &&
		b[5] >= '0' && b[5] <= '9' && b[6] >= '0' && b[6] <= '9' && b[7] == 0 {
		return 1, string(b[4:7])
	}
	if string(b[:4]) == "cdex" {
		return 2, string(b[4:7])
	}
	return 0, ""
}

func carryDex(f *os.File, addr uint64, size uint32, outDir string, kind int, version string, loose bool) bool {
	if size < 0x70 || size > 512<<20 {
		return false
	}
	blob := make([]byte, size)
	n, err := f.ReadAt(blob, int64(addr))
	if err != nil && err != io.EOF {
		return false
	}
	if n != int(size) {
		return false
	}
	if kind == 1 && !loose {
		want := binary.LittleEndian.Uint32(blob[8:12])
		have := adler32.Checksum(blob[12:])
		if want != have {
			return false
		}
	}
	tag := "dex"
	if kind == 2 {
		tag = "cdex"
	}
	if loose {
		tag = "loose_" + tag
	}
	path := fmt.Sprintf("%s/%s_v%s_%x.dex", outDir, tag, version, addr)
	if err := os.WriteFile(path, blob, 0o644); err != nil {
		fmt.Fprintf(os.Stderr, "write %s: %v\n", path, err)
		return false
	}
	fmt.Printf("dumped %s (%d bytes)\n", path, size)
	return true
}

func main() {
	var needle []byte
	for i, a := range os.Args {
		if a == "--find" && i+1 < len(os.Args) {
			needle = []byte(os.Args[i+1])
		}
		if strings.HasPrefix(a, "--find=") {
			needle = []byte(strings.TrimPrefix(a, "--find="))
		}
	}
	if len(os.Args) < 3 {
		fmt.Fprintf(os.Stderr, "usage: %s [--loose] [--find STR] <pid> <outdir>\n", os.Args[0])
		os.Exit(2)
	}
	loose := false
	args := os.Args[1:]
	for len(args) > 0 && strings.HasPrefix(args[0], "--") {
		if args[0] == "--loose" {
			loose = true
		}
		if args[0] == "--find" && len(args) > 1 {
			args = args[1:]
		}
		args = args[1:]
	}
	if len(args) < 2 {
		fmt.Fprintf(os.Stderr, "usage: %s [--loose] <pid> <outdir>\n", os.Args[0])
		os.Exit(2)
	}
	pid, err := strconv.Atoi(args[0])
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(2)
	}
	outDir := args[1]
	if err := os.MkdirAll(outDir, 0o755); err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
	maps, err := parseMaps(pid)
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
	mem, err := os.Open(fmt.Sprintf("/proc/%d/mem", pid))
	if err != nil {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
	defer mem.Close()

	buf := make([]byte, chunkSize+64)
	total := 0
	for _, r := range maps {
		if !strings.HasPrefix(r.perm, "r") {
			continue
		}
		addr := r.start
		for addr < r.end {
			want := r.end - addr
			if want > chunkSize {
				want = chunkSize
			}
			n, err := readAt(mem, addr, buf[:want])
			if n == 0 || (err != nil && err != io.EOF) {
				addr += want
				continue
			}
			for i := 0; i+8 <= n; i++ {
				if needle != nil && bytes.HasPrefix(buf[i:n], needle) {
					fmt.Printf("found %q at 0x%x\n", needle, addr+uint64(i))
				}
				kind, version := isDexMagic(buf[i:])
				if kind == 0 {
					continue
				}
				at := addr + uint64(i)
				var size uint32
				if n-i < 0x30 {
					continue
				}
				if kind == 1 {
					hdr := binary.LittleEndian.Uint32(buf[i+0x24:])
					endian := binary.LittleEndian.Uint32(buf[i+0x28:])
					if hdr != 0x70 || endian != 0x12345678 {
						continue
					}
				}
				size = binary.LittleEndian.Uint32(buf[i+0x20:])
				if at+uint64(size) > r.end {
					continue
				}
				if carryDex(mem, at, size, outDir, kind, version, loose) {
					total++
				}
				i += 0x70
			}
			addr += uint64(n)
		}
	}
	fmt.Printf("total=%d\n", total)
}
