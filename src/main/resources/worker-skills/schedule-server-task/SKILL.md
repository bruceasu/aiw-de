---
name: schedule-server-task
description: Help the user set up, check, or cancel a scheduled server script in AIW-DE. Use when the user asks to run an approved host script once or on a daily, weekday, or weekend schedule.
---

# Schedule a server task

1. Get the script name, task name, run time, and repeat rule. Interpret the time in the server's local time zone. For a one-time run, include the date. Ask about the time zone if the user's time could refer to a different location.
2. Open **定时任务** at `/ui/schedules`. Check the list of available server scripts and registered jobs. Use the script already approved for this job. The task name starts with a lowercase English letter and uses lowercase letters, digits, or hyphens, up to 40 characters.
3. If the job is within the user's request and your tools have permission, register it once. Otherwise give the user the exact form values. If the page is unavailable or the script is missing, report the reason. Leave host configuration changes to the server administrator.
4. Refresh and check the registered name and the scheduler's reported time. Report the script, frequency, time zone and registration result. If a request times out, check whether the name already exists before trying again.

An authorized console client can list scripts and jobs with `GET /api/r1/tools/os-schedules`. Creating a job uses `POST` on the same path with `name`, `script`, `frequency` and `time`. Use `day`, `workday`, `weekend` or `once`, with `HH:mm` or `YYYY-MM-DDTHH:mm` for `once`. Cancel a named job with `POST /api/r1/tools/os-schedules/{name}/delete`. Writes require an authorized Plane session and its CSRF token. The Skill provides instructions only. It grants no access.

The page schedules host scripts. For a request to schedule an ordinary AIW-DE Task, explain that the current Task form has no run-at or repeat setting.
