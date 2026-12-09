# VS Ultra — সম্পূর্ণ কারিগরি ও ব্যবহারিক গাইড (বাংলায়)

এই নথিটি **VS Shell Ultra** প্রকল্পের প্রকৃত কোডবেস ও আর্কিটেকচারের ওপর ভিত্তি করে লেখা হয়েছে। এখানে কোনো কাল্পনিক ফিচার দাবি করা হয়নি; প্রতিটি অধ্যায় প্রকল্পের প্রকৃত মডিউল, API এন্ডপয়েন্ট এবং সীমাবদ্ধতা অনুযায়ী ব্যাখ্যা করা হয়েছে।

---

## সূচিপত্র
1. [VS Code আসলে কী এবং Code OSS / code-server / Monaco কীভাবে আলাদা](#১-vs-code-কী-এবং-বিভিন্ন-রূপের-পার্থক্য)
2. [অভ্যন্তরীণ Hidden VS Code Runtime কীভাবে কাজ করে](#২-hidden-internal-vs-code-runtime-ও-পৃথকীকরণ)
3. [Visible Workbench ও Remote IDE রাউটিং কীভাবে কাজ করে](#৩-visible-workbench-ও-remote-routing)
4. [Localhost ও সার্ভার প্রযুক্তি কীভাবে কাজ করে](#৪-localhost-এবং-built-in-http-runtime)
5. [TCP পোর্ট ও রিজার্ভড পোর্ট কীভাবে কাজ করে](#৫-tcp-পোর্ট-এবং-পোর্ট-ব্যবস্থাপনা)
6. [টার্মিনাল, POSIX শেল, সেশন `cd` ও Termux](#৬-টার্মিনাল-posix-শেল-সেশন-cd-ও-termux)
7. [প্রোগ্রামিং ভাষা ও সৎ সক্ষমতা ম্যাট্রিক্স (Language Capability Matrix)](#৭-প্রোগ্রামিং-ভাষা-সক্ষমতা-ম্যাট্রিক্স)
8. [GitHub OAuth 2.0 অথেনটিকেশন ও রিপোজিটরি ক্লোন](#৮-github-oauth-20-অথেনটিকেশন-ও-গিট)
9. [GitHub Codespaces সংযোগ ও নিয়ন্ত্রণ](#৯-github-codespaces-সংযোগ)
10. [AI ওয়ার্কস্পেস: Standard, Plan Mode, Max Mode ও কমান্ড সাজেশন](#১০-ai-ওয়ার্কস্পেস-ও-মোডসমূহ)
11. [HTTP, HTTPS, TLS, Cookie ও সাইবার নিরাপত্তা](#১১-http-https-tls-ও-সাইবার-নিরাপত্তা)
12. [সিকিউরিটি আর্কিটেকচার, Bridge v1 ও স্যান্ডবক্স](#১২-সিকিউরিটি-আর্কিটেকচার-ও-bridge-v1)
13. [Android WebView, API 30 ও কন্টেইনার বাস্তবতা](#১৩-android-webview-এবং-কন্টেইনার-সীমাবদ্ধতা)
14. [পৃথক User Backup ও Restore সিস্টেম](#১৪-পৃথক-user-backup-এবং-restore-নীতি)
15. [ধাপে ধাপে VS Ultra ব্যবহার করার নিয়ম](#১৫-ধাপে-ধাপে-ব্যবহার-নির্দেশিকা)
16. [সাধারণ সমস্যা ও সমাধান (Troubleshooting)](#১৬-সমস্যা-ও-সমাধান)

---

## ১. VS Code কী এবং বিভিন্ন রূপের পার্থক্য

**Visual Studio Code (VS Code)** হলো একটি পূর্ণাঙ্গ সফটওয়্যার ডেভেলপমেন্ট পরিবেশ (IDE Workbench), যেখানে ফাইল এক্সপ্লোরার, এডিটর ট্যাব, সোর্স কন্ট্রোল (Git), ডিবাগার, এক্সটেনশন হোস্ট, Language Server Protocol (LSP) এবং ইন্টিগ্রেটেড টার্মিনাল থাকে।

অনেকে ভুল করে **Monaco Editor** আর পূর্ণাঙ্গ VS Code-কে এক ভাবেন। প্রকৃত পার্থক্য নিচের টেবিলে দেওয়া হলো:

| পণ্য / প্রযুক্তি | মূল কাজ | ফাইল সিস্টেম ও এক্সটেনশন | লাইসেন্স ও ব্র্যান্ডিং |
| :--- | :--- | :--- | :--- |
| **VS Code Desktop** | Electron-ভিত্তিক ডেস্কটপ IDE | পূর্ণ স্থানীয় ফাইল সিস্টেম + Microsoft Marketplace | Microsoft প্রোপ্রাইটারি বাইনারি ও ব্র্যান্ডিং |
| **Code OSS** | VS Code-এর ওপেন-সোর্স মূল কোড | সম্পূর্ণ ওপেন-সোর্স; তবে MS এক্সটেনশন মার্কেটপ্লেস বাদ | MIT লাইসেন্স |
| **code-server / OpenVSCode Server** | লিনাক্স সার্ভারে চলা ব্রাউজার-ভিত্তিক Code OSS | রিমোট/লোকাল সার্ভারে ফাইল, PTY ও Open VSX এক্সটেনশন চালায় | MIT (স্ব-হোস্টেড সার্ভার হিসেবে বৈধ) |
| **VS Code for the Web (`vscode.dev`)** | ব্রাউজার ওয়েবঅ্যাপ (সার্ভার ছাড়া বা রিমোট টানেলসহ) | স্থানীয় টার্মিনাল সীমিত; GitHub/Codespaces-এ শক্তিশালী | Microsoft-হোস্টেড ওয়েব |
| **Monaco Editor** | শুধুমাত্র কোড লেখার ও সিনট্যাক্স হাইলাইট করার UI কম্পোনেন্ট | **নিজে থেকে** ফাইল এক্সপ্লোরার, টার্মিনাল বা এক্সটেনশন দেয় না | MIT লাইসেন্স |
| **HTML `<textarea>` + Express Preview** | হালকা ইন-অ্যাপ কোড এডিটর ও প্রিভিউ | VS Code Workbench-এর বিকল্প নয়; হালকা এডিটিংয়ের জন্য | VS Shell Ultra বিল্ট-ইন |

---

## ২. Hidden Internal OpenVSCode Server Runtime ও পৃথকীকরণ

প্রকল্পে (`server/vscodeRuntime.ts` ও `server/workspaceRuntime.ts`) অভ্যন্তরীণ **OpenVSCode Server v1.109.5 (Code OSS)** বাইনারি ও কনফিগ এবং ব্যবহারকারীর নিজের প্রোজেক্ট ফাইল **সম্পূর্ণ আলাদা ডিরেক্টরিতে** রাখা হয়েছে:

```text
<os.tmpdir()>/vsshell-runtime/
 ├── internal_vscode_runtime/   <-- OpenVSCode Server v1.109.5 বাইনারি ও ম্যানিফেস্ট (ব্যাকআপে বাদ)
 ├── workspaces/                <-- ইউজারের সব কোড প্রোজেক্ট, যেমন ai-workspace/ (ব্যাকআপে অন্তর্ভুক্ত)
 ├── cache/                     <-- অস্থায়ী ক্যাশ (ব্যাকআপে বাদ)
 ├── logs/                      <-- OpenVSCode ও সার্ভার লগ (ব্যাকআপে বাদ)
 ├── backups/                   <-- জেনারেটেড JSON ব্যাকআপ বান্ডেল
 ├── ai_runtime/sandbox/        <-- AI টার্মিনাল স্যান্ডবক্স কনফিগ
 └── user_terminal/home/        <-- ইউজার পার্সোনাল শেল হোম
```

- `/api/vscode/runtime` এন্ডপয়েন্ট `internal_vscode_runtime/` ডিরেক্টরিতে থাকা `openvscode-server` (`v1.109.5`), PID, লুপব্যাক পোর্ট (`127.0.0.1:3100`), WebSocket PTY (`node-pty`) সক্ষমতা ও `/vscode` প্রক্সি অবস্থা **বাস্তবসম্মতভাবে যাচাই করে** (`inspectVsCodeRuntime`)।
- `POST /api/vscode/runtime/action` (`start` / `stop` / `restart` / `provision` / `verify` / `rollback`) দিয়ে রানটাইম নিয়ন্ত্রণ করা যায় এবং অনাকাঙ্ক্ষিত ক্র্যাশে অটো-রিকভারি হয়।
- `server.ts`-এ **Same-Origin Reverse Proxy (`/vscode`)** যুক্ত করা হয়েছে, যা HTTP ও WebSocket (`httpServer.on('upgrade')`) ট্রাফিক `127.0.0.1:3100`-এ পাঠায় এবং নিরাপদভাবে `X-Frame-Options` সরিয়ে মূল ওয়ার্কস্পেসে Workbench লোড করে।

---

## ৩. Visible Workbench ও Remote IDE রাউটিং

`src/screens/WorkspaceScreen.tsx`-এ এখন প্রাইমারি কোডিং এনভায়রনমেন্ট হলো বাস্তব **OpenVSCode Server Workbench** (`iframe src="/vscode/?folder=..."`), আর পুরোনো `<textarea>` Split Edit ও Preview শুধুমাত্র ঐচ্ছিক সেকেন্ডারি টুল হিসেবে রাখা হয়েছে:

- **`VS Code` (Default Primary Mode)**: পূর্ণাঙ্গ Code OSS এক্সপ্লোরার, এডিটর ট্যাব, সিনট্যাক্স হাইলাইটিং, কমান্ড প্যালেট এবং `node-pty` ইন্টিগ্রেটেড টার্মিনাল সরাসরি সক্রিয় ওয়ার্কস্পেস ফোল্ডারের ওপর খোলে।
- **`Split Edit` / `Preview`**: দ্রুত লাইভ HTML/CSS/JS প্রিভিউ এবং DevTools Console/Network ইভেন্ট দেখার সেকেন্ডারি ভিউ।
- **`GITHUB_CODESPACES` মোড**: `github.com/codespaces` কখনোই ভাঙা `<iframe>`-এ খোলা হয় না; বরং OAuth API-ভিত্তিক Codespaces Discovery, Start/Stop, নতুন ট্যাবে Workbench ওপেন এবং লোকাল OpenVSCode-এ রিপোজিটরি ক্লোন করার প্যানেল দেখায়।
- **Command Palette (`Ctrl+Shift+P`)**: `src/components/CommandPaletteModal.tsx`-এর মাধ্যমে যেকোনো ফাইল খোলা, সেভ করা, ফরম্যাট করা বা Git/Extensions/Data হাব দ্রুত খোলা যায়।

---

## ৪. Localhost এবং Built-in HTTP Runtime

**Localhost (`127.0.0.1` বা IPv6 `::1`)** হলো আপনার নিজস্ব ডিভাইস বা কন্টেইনারের ভেতরের নেটওয়ার্ক লুপব্যাক ঠিকানা। অ্যান্ড্রয়েড ফোনের `127.0.0.1` আর দূরবর্তী GitHub Codespaces সার্ভারের `127.0.0.1` **একই মেশিন নয়**—সেগুলোর মধ্যে সংযোগ ঘটাতে **Port Forwarding** বা HTTPS টানেল প্রয়োজন হয়।

**Built-in HTTP Runtime** (`server/workspaceRuntime.ts`):
- প্রতিটি সক্রিয় প্রোজেক্টের জন্য নোড `http.createServer` দিয়ে `127.0.0.1:<port>`-এ একটি বাস্তব HTTP সার্ভার চালু করে।
- স্বয়ংক্রিয়ভাবে `/health` এন্ডপয়েন্ট পরীক্ষা করে `RUNNING`, `RUNNING_UNVERIFIED`, `STOPPED` বা `FAILED` লাইফসাইকেল আপডেট করে।
- `POST /api/preview/:slug` রুটে লাইভ প্রিভিউতে Console, Error ও Fetch নেটওয়ার্ক লগ ক্যাপচার করার জন্য Harness স্ক্রিপ্ট ইনজেক্ট করে।

---

## ৫. TCP পোর্ট এবং পোর্ট ব্যবস্থাপনা

একই মেশিনে একাধিক সার্ভার আলাদা **TCP Port** ব্যবহার করে চলে:
- **পোর্ট `3000`**: VS Ultra-এর মূল Express + Vite অ্যাপ সার্ভার ও `/vscode` রিভার্স প্রক্সি।
- **পোর্ট `3100`**: অভ্যন্তরীণ **OpenVSCode Server** (`127.0.0.1:3100`, `--server-base-path /vscode`)।
- **পোর্ট `8081`–`8099`**: ব্যবহারকারীর প্রোজেক্ট ওয়ার্কস্পেস প্রিভিউ সার্ভার (`/preview/<slug>/`)।
- পোর্ট ব্যস্ত থাকলে `probeHttpPort` দিয়ে পরবর্তী ফাঁকা পোর্ট অটো-সিলেক্ট হয় যাতে EADDRINUSE ক্র্যাশ না ঘটে।

---

## ৬. টার্মিনাল, `node-pty`, POSIX শেল, সেশন `cd` ও Termux

টার্মিনালের অংশগুলো:
- **OpenVSCode Integrated Terminal (`node-pty`)**: `openvscode-server`-এর ভেতরে থাকা `node-pty` মডিউল এই Linux x86_64 gVisor পরিবেশেও বাস্তব PTY স্পন (`sh` / `bash`) করতে সক্ষম—ফলে VS Code Workbench-এর ভেতরের টার্মিনাল সরাসরি সক্রিয় ওয়ার্কস্পেস ফোল্ডারে চলে।
- **In-App Terminal UI**: `src/screens/UserTerminalScreen.tsx` (মাল্টি-সেশন ট্যাব, Split View, ANSI SGR রঙ পার্সার, `Sync CWD` বাটন, সার্চ ও হিস্ট্রি)।
- **Active Workspace CWD Sync**: সেশনের ডিফল্ট `cwd` সবসময় `workspaces/<activeSlug>`-এ সেট থাকে এবং `/api/terminal/sessions/bind` দিয়ে প্রোফাইল বদলালেই সিঙ্ক হয়। বিল্ট-ইন কমান্ড: `help`, `ws-info`, `ws-tools`, `ws-files`, `ws-vscode`, `ws-ansi`, `cd <dir>`।
- **Termux ও Android**: Android ডিভাইসে Termux (`RUN_COMMAND`) একটি পৃথক অ্যাপ্লিকেশন স্যান্ডবক্স। বর্তমান Linux x86_64 হোস্ট কন্টেইনারে Termux বা Android SDK উপস্থিত নেই—এবং UI ও ডায়াগনস্টিকস তা সৎভাবে জানায়।

---

## ৭. প্রোগ্রামিং ভাষা সক্ষমতা ম্যাট্রিক্স

শুধুমাত্র ফাইল খোলা গেলেই ভাষাটির পূর্ণ সাপোর্ট আছে বলা যায় না। `src/utils/capabilityMatrix.ts`-এ সংরক্ষিত প্রকৃত সক্ষমতা নিচে দেওয়া হলো:

| ভাষা | ফাইল এডিটিং | হাইলাইটিং / ফরম্যাট | LSP / Autocomplete | ডিবাগিং | এই কন্টেইনারে Build/Run | ঘাটতি উপাদান |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| **HTML / CSS** | হ্যাঁ (Split Preview) | লাইন নম্বর ও `<script>` লিন্ট | নেই (code-server-এ পাওয়া যায়) | Preview Console & Network | হ্যাঁ (Built-in Express) | স্ট্যাটিক ওয়েবের জন্য পূর্ণ |
| **JavaScript (Node.js)** | হ্যাঁ | বেসিক + Terminal | নেই (code-server-এ পাওয়া যায়) | Stdout/stderr + DevTools | হ্যাঁ (`node`, `npm` আছে) | DAP ব্রেকপয়েন্ট ডিবাগার |
| **TypeScript** | হ্যাঁ | বেসিক + `tsc --noEmit` | নেই (code-server লাগবে) | `tsc` এরর ডায়াগনস্টিক | হ্যাঁ (`tsx`, `typescript` আছে) | Monaco TS Worker / LSP |
| **Python** | হ্যাঁ | বেসিক এডিটর | code-server + Pyright প্রয়োজন | Terminal ট্রেসব্যাক | পরিবেশ-নির্ভর (`ws-tools` দেখুন) | `python3`/`pip` হোস্টে থাকলে চলে |
| **JSON / YAML / MD / CSV** | হ্যাঁ | লাইভ JSON যাচাই ও Fmt | Sandbox এক্সটেনশন | ইনলাইন সিনট্যাক্স চেক | হ্যাঁ | YAML স্কিমা LSP |
| **Kotlin / Java (Android)** | টেক্সট এডিট মাত্র | প্লেইন মনোস্পেস | নেই | নেই | **অসম্ভব** (`ANDROID_HOME`, `gradle`, `javac` নেই) | JDK 17+, Android SDK, Gradle |
| **Go / Rust / C / C++ / C# / PHP / Ruby / Dart** | টেক্সট এডিট মাত্র | প্লেইন মনোস্পেস | code-server / Codespaces লাগবে | নেই | `ws-tools` অনুযায়ী সীমিত | সংশ্লিষ্ট কম্পাইলার টুলচেইন |

---

## ৮. GitHub OAuth 2.0 অথেনটিকেশন ও গিট

`server/githubAuth.ts` ও `server/gitAndData.ts`-এ বাস্তব OAuth 2.0 এবং নিরাপদ গিট সিঙ্ক যুক্ত হয়েছে:
1. **Popup OAuth Flow**:
   - `/api/auth/github/url` নিরাপদ র‍্যান্ডম `state` তৈরি করে `https://github.com/login/oauth/authorize` URL পাঠায় (`repo`, `read:user`, `codespace` স্কোপসহ)।
   - GitHub অনুমোদনের পর `/auth/github/callback` এন্ডপয়েন্ট সার্ভারে `access_token` বিনিময় করে এবং ব্রাউজারে টোকেন না পাঠিয়ে কেবল **HttpOnly; Secure; SameSite=None; Partitioned** কুকিতে সেশন আইডি (`vsshell_gh_sid`) সেট করে ও `window.opener.postMessage({ type: 'OAUTH_AUTH_SUCCESS' })` দিয়ে পপআপ বন্ধ করে।
2. **নির্ধারিত Callback URL সমূহ**:
   - **Dev URL**: `https://ais-dev-vcpfkic27e6mruot5gbmle-938140376417.asia-northeast1.run.app/auth/github/callback`
   - **Shared URL**: `https://ais-pre-vcpfkic27e6mruot5gbmle-938140376417.asia-northeast1.run.app/auth/github/callback`
3. **টোকেন-নিরাপদ Git Clone / Fetch / Pull / Push**:
   - কমান্ড চালানোর সময় `.git/config`-এ বা ইউআরএলে টোকেন সেভ না করে ক্ষণস্থায়ী `GIT_ASKPASS` শেল স্ক্রিপ্ট তৈরি হয় এবং `finally` ব্লকে সাথে সাথে মুছে ফেলা হয়।
4. **সীমাবদ্ধতা**: সার্ভারে `GITHUB_CLIENT_ID` এবং `GITHUB_CLIENT_SECRET` এনভায়রনমেন্ট ভেরিয়েবল না বসালে `/api/auth/github/url` সৎভাবে `HTTP 503` দেখায় (লোকাল Git `init/commit/branch` তবুও অফলাইনে কাজ করে)।

---

## ৯. GitHub Codespaces সংযোগ ও মেরামত

- **কেন সরাসরি `<iframe>` কাজ করে না**: `https://github.com/codespaces` রেসপন্স হেডারে `X-Frame-Options: DENY` এবং CSP `frame-ancestors 'none'` পাঠায়; তাই ব্রাউজার কখনোই এটিকে ইন-অ্যাপ iframe-এ রেন্ডার করতে দেয় না।
- **সংশোধিত আর্কিটেকচার**: `WorkspaceScreen.tsx`-এ Codespaces প্রোফাইলের জন্য ভাঙা iframe সরিয়ে ডেডিকেটেড **Codespaces Connection & Recovery Panel** বসানো হয়েছে:
  - `/api/github/codespaces` প্রকৃত GitHub REST API থেকে ব্যবহারকারীর Codespace তালিকা, মেশিন ও অবস্থা আনে।
  - `/api/github/codespaces/:name/start` এবং `/stop` দিয়ে Codespace নিয়ন্ত্রণ করা যায়।
  - `webUrl` নিরাপদভাবে আলাদা ট্যাবে (`target="_blank"`) খোলা যায় অথবা GitHub রিপোজিটরি সরাসরি লোকাল **OpenVSCode Server** ওয়ার্কস্পেসে `Clone & Open` করা যায়।

---

## ১০. AI ওয়ার্কস্পেস ও `ActiveWorkspaceIdentity` সিঙ্ক

`src/types/models.ts`-এর `ActiveWorkspaceIdentity` মডেল নিশ্চিত করে যে **OpenVSCode Workbench**, **Terminal (`cwd`)**, **Git** এবং **AI Assistant**—সবাই ঠিক একই ডিস্ক ডিরেক্টরিতে (`workspaces/<workspaceSlug>`) কাজ করছে:
1. **Standard Mode**: সক্রিয় VS Code ওয়ার্কস্পেসে সরাসরি ফাইল পড়া/তৈরি করা (`Create file <path>`), `Active workspace` অবস্থা দেখা ও 22-Step টেমপ্লেট বিল্ডার নতুন বিচ্ছিন্ন প্রোফাইল না বানিয়েই সক্রিয় ওয়ার্কস্পেসে চালাই।
2. **Plan Mode (Read-Only)**: কোনো ফাইল না বদলে সক্রিয় ওয়ার্কস্পেসের ডিরেক্টরি, ফাইল তালিকা ও ব্রাঞ্চ দেখে ধাপে ধাপে পরিকল্পনা দেয়।
3. **Max Mode & Server Agent**: `GEMINI_API_KEY` থাকলে `@google/genai` (`gemini-4-hydrogen`) দিয়ে স্ট্রিমিং ও টুল-ভিত্তিক ওয়ার্কস্পেস অপারেশন চালায়—প্রতিটি ধাপে `workspaceContext` হিসেবে সক্রিয় `ActiveWorkspaceIdentity` পাঠানো হয়।

**Contextual Workspace Command Suggestions**: `suggestContextualCommands()` বর্তমান ওয়ার্কস্পেসের ফাইল, Git অবস্থা এবং রানিং পোর্ট দেখে প্রাসঙ্গিক কমান্ড সাজেশন দেয়। মিউটেটিং বা গুরুত্বপূর্ণ কমান্ড রান করার আগে ব্যবহারকারীর **Review & Run** অনুমোদন নেওয়া বাধ্যতামূলক।

---

## ১১. HTTP, HTTPS, TLS ও সাইবার নিরাপত্তা

- **HTTP বনাম HTTPS (TLS)**: সাধারণ HTTP প্লেইনটেক্সটে ডেটা পাঠায়; HTTPS-এ TLS এনক্রিপশন থাকায় মাঝপথের কেউ (MITM) আপনার OAuth টোকেন, কোড বা কুকি পড়তে বা পাল্টাতে পারে না।
- **CORS ও Origin Validation**: `server.ts` এবং `POST` API গুলোতে `isTrustedBridgeOrigin()` দিয়ে অনুরোধের Origin যাচাই করা হয়।
- **API Key সুরক্ষা**: `GEMINI_API_KEY`, `GITHUB_CLIENT_SECRET` এবং GitHub Access Token কেবল Node সার্ভারেই থাকে; ফ্রন্টএন্ড JavaScript বা `localStorage`-এ কখনো সংরক্ষণ করা হয় না।
- **কমান্ড ইনজেকশন ও পাথ ট্রাভার্সাল প্রতিরোধ**: `server/safety.ts` বিপজ্জনক কমান্ড ব্লক/নিশ্চিতকরণ গেট দেয় এবং `resolveSafePath` ওয়ার্কস্পেসের বাইরে `../` প্রবেশ আটকায়।

---

## ১২. সিকিউরিটি আর্কিটেকচার ও Bridge v1

- **Bridge Protocol v1** (`src/bridge/protocol.ts`): পেলোড সাইজ সীমা, অনুমোদিত মেসেজ স্কিমা এবং Trusted Origin চেক বজায় রাখা হয়েছে।
- **Extension Sandbox**: `WorkbenchToolsModal`-এর প্রতিটি এক্সটেনশন strict `sandbox="allow-scripts"` যুক্ত আলাদা `<iframe>`-এ চলে, যেখানে `allow-same-origin` নেই—ফলে প্যারেন্ট DOM বা কুকিতে হাত দিতে পারে না।
- **Log Redaction**: `redactSensitiveText()` টার্মিনাল আউটপুট বা Git ত্রুটি থেকে `ghp_`, `Bearer` বা `AIza...` প্যাটার্নের সিক্রেট অটো-লুকিয়ে ফেলে।

---

## ১৩. Android WebView এবং কন্টেইনার বাস্তবতা

- পূর্ণাঙ্গ Android প্রোজেক্টে Kotlin + Android System WebView (`WebViewAssetLoader`, `BridgeProtocolV1`, API 30 / ARM64 টার্গেট, মেমরি অপটিমাইজেশন) ব্যবহৃত হয়।
- **সত্য বিবৃতি**: এই বর্তমান ওয়েব ডেভেলপমেন্ট কন্টেইনার পরিবেশে `ANDROID_HOME`, Gradle, JDK বা `adb` অনুপস্থিত এবং কোনো Android `app/` সোর্স ডিরেক্টরি এখানে মাউন্ট করা নেই। তাই এই পরিবেশ থেকে Android APK কম্পাইল বা ফিজিক্যাল ডিভাইস টেস্ট করা সম্ভব নয়—এবং কোনো কাল্পনিক APK ফলাফল দাবি করা হয়নি।

---

## ১৪. পৃথক User Backup এবং Restore নীতি

`src/utils/backupPolicy.ts` ও `server/backupManager.ts`-এ কঠোর ব্যাকআপ নীতি কার্যকর করা হয়েছে:

**কী কী ব্যাকআপে নেওয়া যায় (User-Selectable Scopes)**:
- `workspaces`: `workspaces/<slug>/`-এ থাকা ব্যবহারকারীর সোর্স কোড ও কনফিগ।
- `profiles`: সেভ করা সার্ভার ও IDE প্রোফাইল।
- `settings`: থিম ও এডিটর সেটিংস (**PIN Hash ও এনক্রিপ্টেড ভল্ট পাসওয়ার্ড বাদ দিয়ে**)।
- `prompts`: Prompt Studio টেমপ্লেট।
- `extensionsConfig`: এক্সটেনশন Enable/Disable স্টেট।
- `chatHistory` (ঐচ্ছিক): AI চ্যাট লগ।

**কী কী স্বয়ংক্রিয়ভাবে বাদ (Excluded) দেওয়া হয়**:
- `internal_vscode_runtime/` (অভ্যন্তরীণ রানটাইম বাইনারি ও ম্যানিফেস্ট)
- `node_modules/`, `.cache/`, `cache/`, `.next/`, `dist/`, `build/`
- `logs/`, `*.log`, `tmp/`, `*.pid`, `*.sock`, `*.swp`
- `.git/` এবং `.env` / `.env.local` সিক্রেট ফাইল

**Integrity Verification**: প্রতিবার `POST /api/backup/export`-এ `formatVersion: 2` ম্যানিফেস্টে **SHA-256 চেকসাম** তৈরি হয় এবং `POST /api/backup/restore`-এ ফাইলটি বিকৃত বা ভুয়া হলে সাথে সাথে প্রত্যাখ্যান করে।

---

## ১৫. ধাপে ধাপে ব্যবহার নির্দেশিকা

1. **প্রোফাইল তৈরি বা নির্বাচন**: `Profiles` ট্যাবে গিয়ে Embedded IDE, Localhost পোর্ট, External Termux code-server, অথবা Remote IDE প্রোফাইল লঞ্চ করুন।
2. **Workspace & Command Palette**: `Workspace` ট্যাবে ফাইল তৈরি/এডিট করুন, প্রিভিউ ও DevTools দেখুন অথবা `Ctrl+Shift+P` চেপে Command Palette ব্যবহার করুন।
3. **GitHub & Codespaces সংযোগ**: `Workbench` -> `Git & GitHub` ট্যাবে `Connect GitHub OAuth` চাপুন (সার্ভারে Client ID/Secret সেট করা থাকলে), রিপোজিটরি Clone করুন বা Codespace Start/Open করুন।
4. **টার্মিনাল ও `cd`**: `Terminal` ট্যাবে `ws-info`, `ws-vscode`, `ws-tools` বা সেশনভিত্তিক `cd <folder>` চালান।
5. **AI সহকারী ও মোড নির্বাচন**: `AI Chat` ট্যাবে `Standard`, `Plan Mode` বা `Max Mode` বেছে নিন, উপরের Contextual Command চিপ থেকে কমান্ড রিভিউ করে চালান, এবং `Project Intel` সাবট্যাবে Capability Matrix দেখুন।
6. **নিরাপদ ব্যাকআপ**: `Settings` ট্যাবের **Separated User Backup & Restore** সেকশনে প্রয়োজনীয় Scope নির্বাচন করে **Export Separated Backup (.json)** করুন এবং দরকার হলে JSON ফাইল আপলোড করে Restore করুন।

---

## ১৬. সমস্যা ও সমাধান

- **"GitHub OAuth Env Not Configured" (HTTP 503)**: সার্ভারে `.env` বা এনভায়রনমেন্টে `GITHUB_CLIENT_ID` ও `GITHUB_CLIENT_SECRET` যোগ করুন এবং GitHub OAuth App-এ উপরের Dev/Shared Callback URL যুক্ত করুন।
- **"Gemini Streaming API Key Missing"**: সার্ভার সাইডে `GEMINI_API_KEY` সেট করুন; কী ছাড়াও অফলাইন General Assistant ও Plan Mode কাজ করতে থাকবে।
- **`code-server` মোডে Embedded দেখায়**: `CODE_SERVER_URL` সেট করা আছে কি না বা URL-টি সক্রিয় আছে কি না `Terminal`-এ `ws-vscode` লিখে যাচাই করুন।
- **Backup Restore ব্যর্থ হয় ("checksum mismatch")**: ডাউনলোড করা `.json` ব্যাকআপ ফাইলটি ম্যানুয়ালি এডিট করবেন না, কারণ SHA-256 স্বাক্ষর নষ্ট হলে নিরাপত্তা স্বার্থে Restore ব্লক করা হয়।
