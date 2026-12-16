# Quick start: local Plane and Worker

Use JDK 25 and Maven 3.9+. The Worker has its own environment and dependency setup; see the [Worker deployment guide](../../../employ/README.md#install). Start with text work; a Git repository, workspace and Codex CLI are optional.

## Start the local Plane

Create `data` in the project root and edit the root `.env`:

```dotenv
AIW_DB_URL=jdbc:sqlite:./data/aiw.db
AIW_BIND_ADDRESS=127.0.0.1
AIW_WEB_CONSOLE_USERNAME=admin
AIW_WEB_CONSOLE_PASSWORD=replace-with-your-own-admin-password
```

The database directory must exist. The default active profile is `sqlite`, with the built-in URL `jdbc:sqlite:d:/temp/data/aiwde.db`. Set `AIW_DB_URL` explicitly as above so the path works on your device. Switching to PostgreSQL also requires the matching profile, driver and database mode; changing only the URL under the SQLite profile is insufficient. The password configures the Plane administrator and the Owner used for local Secretary enrollment; the Secretary does not ask you to enter that password again.

Windows PowerShell, from the project root:

```powershell
New-Item -ItemType Directory -Force data | Out-Null
.\scripts\startup.bat
```

Linux / macOS Bash, from the project root:

```bash
mkdir -p data
bash scripts/startup.sh
```

Both startup scripts load the root `.env`. If you use `mvn spring-boot:run` directly, set the same variables in that process environment; Maven does not load this file. Open `http://127.0.0.1:8080/ui`. For a fresh trial, point the application at an empty database so Flyway can apply V1. If you have an older database, keep it with its matching application release and configure a new database path. See the [database setup and backup guide](../current-zh/DEPLOYMENT-AND-OPERATIONS.md#database-upgrade).

## Connect a model and start work

In Agent factory, choose the connection, model and execution method. API keys can come from `OPENAI_API_KEY` or `DEEPSEEK_API_KEY` in the Python process environment; compatible services let you choose the variable name in settings. Select a listed model or enter its name. Use the existing sign-in entry for a ChatGPT connection. Codex app-server is a fallback Runtime.

The factory starts local Workers when needed. A remote Worker manages its own model connection and cannot assume access to credential files on the Plane device. If work fails, inspect the reason and existing results before choosing retry or repair.

- Use Tasks for a direct request and explicitly start it.
- Describe the outcome in Wish Pool and choose **Send to the manager**. Reply to questions in the conversation. The manager adds agreed details to the goal and assigns an employee when the wish is ready. Choose **View employee task** to follow progress. Use **Supporting materials and discussion** to review attachments.
- Paste a screenshot into the message box or choose an image file. Check the thumbnails before sending. The assigned employee receives the images submitted to the manager.
- Use Workflows for task, LLM decision and human-question nodes. Review the draft before starting business work.
- Use Workers to observe actual work, and Pending work for questions and approvals. Stopping new claims lets current work continue. Marking a Worker offline does not terminate its remote process.

## Connect the independent Secretary project

The Secretary has its own project, runtime, model settings and private database. See the [Secretary project guide](../../../personal-secretary/README.md) for startup and Plane connection steps.
## Other devices and remote access

Keep local mode bound to `127.0.0.1`. For remote Plane access, follow [Agent mTLS deployment](../current-zh/AGENT-MTLS-DEPLOYMENT.md) for HTTPS, trust and client certificates.

For remote Worker installation, credentials and startup, see the [Worker deployment guide](../../../employ/README.md#install). The Secretary's independent deployment and LOCAL/REMOTE pairing steps are in the [Secretary project guide](../../../personal-secretary/README.md).