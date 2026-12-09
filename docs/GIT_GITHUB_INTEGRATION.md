# Git & GitHub Integration

## Real Workspace Git CLI (`server/gitAndData.ts`)
- Uses `spawn('git', ...)` directly (no shell string interpolation) inside the active workspace directory.
- Exposes `GET /api/git/:slug/status` and `POST /api/git/:slug/action` for:
  - Initializing a local repository (`git init -b main`)
  - Inspecting status (`git status --porcelain`), branches, remotes, and commit history (`git log`)
  - Staging/unstaging files, viewing real working/staged diffs (`git diff`), creating/switching branches, and committing.

## GitHub Integration & Limitations
The Workbench Git panel inspects configured remotes and reports honestly when GitHub OAuth / personal access tokens or remote push targets are absent (`connected: false`, clear missing-credential explanation) rather than simulating remote PRs, issues, or pushes.
