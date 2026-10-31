# Task 06 — adversarial UX review (findings only, no edits)

Worktree: /home/shizuku/Repo/sports-world-campus-analysis/client.
Read first: `.design/run-shell-spec.md` (the contract), `client/README.md`, `ui/CampusRunApp.kt`,
`ui/run/RunScreen.kt`, `ui/profile/*.kt`, `ui/teacher/TeacherScreen.kt`, and the screenshots in
`/tmp/campusrun-shots/` plus any newer ones under `client/screenshots/`.
Reference method: 《别让我思考》 (Krug) — first-viewport comprehension, one primary action,
no dead ends, obvious > self-evident.

## Scope
Review ONLY; do not modify product files. You may write a report file at
`client/docs/2026-10-31-ux-review.md` if useful, and you may keep scratch files under /tmp.

## What to produce
1. A prioritized list (P0/P1/P2) of usability defects with: screen, what the user sees, what
   they cannot figure out, the evidence (screenshot region or code line), and a concrete fix.
2. A check against the contract: (a) bottom bar has exactly 2 items; (b) teacher is reachable
   only through 我的; (c) 跑步 has no scroll container; (d) every state has exactly one primary
   action; (e) FINISHED shows honest upload status (已上传 / 待上传 / 上传失败 + 重试);
   (f) no copy still claims "轨迹只保存在本机" or "不上传服务器" anywhere user-visible.
3. A short "does the screen feel premium" assessment: spacing rhythm, typographic hierarchy,
   tabular figures, motion, dark mode; call out anything that reads as a default-template app.
4. Explicitly list what is GOOD so the team does not regress it.

## Constraints
- No file edits outside the report file. No commits.
- Run the app on `CampusRun_QA` (`$ANDROID_HOME/emulator/emulator -avd CampusRun_QA -no-window -no-audio -gpu swiftshader_indirect &`) to take your own screenshots if the existing ones are stale; report the paths.
- Judge against the spec, not your taste; when you disagree with the spec, say so separately under "spec concerns".

## Observable acceptance
- `worker_done` body: top 5 defects, the contract checklist result (each item yes/no with evidence),
  and any P0 that must block release.
