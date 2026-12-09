---
id: web-ts-react-vercel-supabase
title: Full-Stack TypeScript, React, Next.js, Node & Supabase
description: Parallel fetches, strict TS, React/Vite/Next caching, Supabase RLS policies, and DOM XSS defenses.
triggers: typescript, ts, javascript, js, react, next, vite, node, supabase, postgres, rls, tailwind, express
source: https://github.com/vercel-labs/agent-skills
---

# Full-Stack Web & Supabase Engineering
- **TypeScript (`dzharii/awesome-typescript`)**: Enable `strict: true`, avoid `as any`, and model async states as discriminated unions.
- **Vercel React/Next.js (`vercel-labs/agent-skills`)**: Eliminate async waterfalls with `Promise.all`, minimize client JS bundles, and verify rendered localhost UI cleanly.
- **Supabase & PostgreSQL (`supabase/agent-skills`)**: Always enable Row-Level Security (RLS) with explicit `auth.uid()` policies, add indexes on foreign keys, and never expose `service_role` keys in client code.
- **DOM Safety (`sorrycc/awesome-javascript`)**: Prefer `textContent` over `innerHTML` / `dangerouslySetInnerHTML`.
