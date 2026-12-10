#!/usr/bin/env python3

import datetime
import os
import random
import re
import subprocess
import sys
import time


# ============================================================
# Help
# ============================================================

def usage():
    print(
        r"""
Usage:
  every [-n NAME] day at HH:mm CMD
  every [-n NAME] weekend at HH:mm CMD
  every [-n NAME] workday at HH:mm CMD

  every [-n NAME] Mon at HH:mm CMD
  every [-n NAME] Mon,Wed,Fri at HH:mm CMD
  every [-n NAME] Mon-Thu at HH:mm CMD

  every [-n NAME] N hours [starting HH:mm] CMD
  every [-n NAME] hour [starting HH:mm] CMD

  every [-n NAME] N minutes [starting HH:mm] CMD
  every [-n NAME] minute [starting HH:mm] CMD

  every [-n NAME] month on DD at HH:mm CMD
  every [-n NAME] month on First at HH:mm CMD
  every [-n NAME] month on Last at HH:mm CMD

  every [-n NAME] month on Mon at HH:mm CMD
  every [-n NAME] month on Mon:1 at HH:mm CMD
  every [-n NAME] month on Mon:2 at HH:mm CMD
  every [-n NAME] month on Mon:3 at HH:mm CMD
  every [-n NAME] month on Mon:4 at HH:mm CMD
  every [-n NAME] month on Mon:Last at HH:mm CMD

Options:
  -n, --name NAME    Job name
  -h, --help         Show this help

Examples:
  every day at 08:00 "/opt/jobs/job.sh"

  every -n backup day at 20:00 "/opt/jobs/backup.sh"

  every workday at 09:00 "/opt/jobs/check.sh"

  every Mon-Fri at 09:00 "/opt/jobs/check.sh"

  every Mon,Wed,Fri at 12:30 "/opt/jobs/report.sh"

  every 15 minutes "/opt/jobs/poll.sh"

  every 15 minutes starting 09:05 "/opt/jobs/poll.sh"

  every 3 hours starting 10:30 "/opt/jobs/job.sh"

  every month on 15 at 08:00 "/opt/jobs/monthly.sh"

  every month on Last at 08:00 "/opt/jobs/month-end.sh"

  every month on Mon:1 at 08:00 "/opt/jobs/report.sh"

  every month on Fri:Last at 18:00 "/opt/jobs/report.sh"

Notes:
  Jobs are stored in the current user's crontab.

  Named jobs are marked with:
      # every:NAME

  If -n is omitted, a random name is generated.

  Commands containing shell operators should normally be quoted:
      every day at 08:00 "cd /opt/app && ./run.sh >> log/run.log 2>&1"
""".strip()
    )


# ============================================================
# Error
# ============================================================

def fail(message):
    print(f"ERROR: {message}", file=sys.stderr)
    sys.exit(1)


# ============================================================
# Time
# ============================================================

def parse_time(value):
    m = re.fullmatch(r"(\d{1,2}):(\d{2})", value)

    if not m:
        fail(f"invalid time: {value}")

    hour = int(m.group(1))
    minute = int(m.group(2))

    if not 0 <= hour <= 23:
        fail(f"invalid hour: {hour}")

    if not 0 <= minute <= 59:
        fail(f"invalid minute: {minute}")

    return hour, minute


# ============================================================
# Weekday
# ============================================================

WEEKDAYS = {
    "sun": 0,
    "mon": 1,
    "tue": 2,
    "wed": 3,
    "thu": 4,
    "fri": 5,
    "sat": 6,
}


def weekday_number(value):
    key = value.lower()

    if key not in WEEKDAYS:
        fail(f"invalid weekday: {value}")

    return WEEKDAYS[key]


def expand_weekdays(value):
    result = []

    for part in value.split(","):
        part = part.strip()

        m = re.fullmatch(
            r"([A-Za-z]{3})-([A-Za-z]{3})",
            part
        )

        if not m:
            result.append(weekday_number(part))
            continue

        first = weekday_number(m.group(1))
        last = weekday_number(m.group(2))

        current = first

        while True:
            result.append(current)

            if current == last:
                break

            current = (current + 1) % 7

    # Preserve order, remove duplicates.
    result = list(dict.fromkeys(result))

    return ",".join(str(x) for x in result)


# ============================================================
# Command
# ============================================================

def get_command(args, start):
    if start >= len(args):
        fail("missing command")

    # Normally CMD should be passed as one quoted argument.
    # Joining also permits simple unquoted commands.
    return " ".join(args[start:])


def escape_cron_percent(command):
    """
    cron interprets an unescaped % specially.
    Escape any % not already escaped.
    """
    return re.sub(r"(?<!\\)%", r"\\%", command)


# ============================================================
# Crontab
# ============================================================

def read_crontab():
    result = subprocess.run(
        ["crontab", "-l"],
        text=True,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        env={**os.environ, "LC_ALL": "C"},
    )

    if result.returncode == 0:
        return result.stdout

    if result.returncode == 1 and result.stderr.strip().startswith("no crontab for "):
        return ""
    fail(result.stderr.strip() or "failed to read crontab")


def name_exists(content, name):
    marker = f"# every:{name}"

    return any(
        line.strip() == marker
        for line in content.splitlines()
    )


def install_job(name, cron_expression, command):
    current = read_crontab()

    if name_exists(current, name):
        fail(f"job already exists: {name}")

    command = escape_cron_percent(command)

    marker = f"# every:{name}"
    entry = f"{cron_expression} {command}"

    new_content = current

    if new_content and not new_content.endswith("\n"):
        new_content += "\n"

    if new_content:
        new_content += "\n"

    new_content += marker + "\n"
    new_content += entry + "\n"

    result = subprocess.run(
        ["crontab", "-"],
        input=new_content,
        text=True,
    )

    if result.returncode != 0:
        fail("failed to update crontab")

    print(f"Job      : {name}")
    print(f"Schedule : {cron_expression}")
    print(f"Command  : {command}")


# ============================================================
# Generated job name
# ============================================================

def generated_name():
    now = datetime.datetime.now()

    return (
        "every-"
        + now.strftime("%Y%m%d-%H%M%S")
        + "-"
        + str(random.randint(1000, 9999))
    )


def validate_name(name):
    if not re.fullmatch(r"[A-Za-z0-9._-]+", name):
        fail(
            f"invalid job name: {name}\n"
            "Allowed characters: A-Z a-z 0-9 . _ -"
        )


# ============================================================
# Interval anchor
# ============================================================

def next_anchor(hour, minute):
    """
    Return next local occurrence of HH:mm as Unix epoch minute.
    """

    now = datetime.datetime.now()

    anchor = now.replace(
        hour=hour,
        minute=minute,
        second=0,
        microsecond=0
    )

    if anchor <= now:
        anchor += datetime.timedelta(days=1)

    epoch_seconds = int(time.mktime(anchor.timetuple()))

    return epoch_seconds // 60


def strict_interval_condition(interval_minutes, hour, minute):
    """
    Create a shell condition implementing a strict recurrence
    anchored at the next occurrence of HH:mm.

    cron itself runs frequently; the shell condition determines
    whether this minute is a real execution point.
    """

    anchor = next_anchor(hour, minute)

    # % must already be escaped for cron.
    #
    # Use epoch minutes instead of seconds so a few seconds of
    # cron startup delay do not affect the calculation.

    return (
        f'now=$(( $(date +\\%s) / 60 )); '
        f'[ "$now" -ge {anchor} ] && '
        f'[ $(( (now - {anchor}) % {interval_minutes} )) -eq 0 ]'
    )


# ============================================================
# Monthly schedule
# ============================================================

def handle_month(args, name):
    #
    # month on CONDITION at HH:mm CMD
    #

    if len(args) < 6:
        fail("usage: every month on CONDITION at HH:mm CMD")

    if args[1].lower() != "on":
        fail("expected 'on'")

    condition = args[2]

    if args[3].lower() != "at":
        fail("expected 'at'")

    hour, minute = parse_time(args[4])
    command = get_command(args, 5)

    # --------------------------------------------------------
    # First day of month
    # --------------------------------------------------------

    if condition.lower() == "first":
        cron = f"{minute} {hour} 1 * *"
        install_job(name, cron, command)
        return

    # --------------------------------------------------------
    # Last day of month
    #
    # Run every day at target time but only execute if
    # tomorrow is the first day of a month.
    # --------------------------------------------------------

    if condition.lower() == "last":
        cron = f"{minute} {hour} * * *"

        wrapped = (
            '[ "$(date -d tomorrow +\\%d)" = "01" ]'
            f" && {command}"
        )

        install_job(name, cron, wrapped)
        return

    # --------------------------------------------------------
    # Numeric day
    # --------------------------------------------------------

    if re.fullmatch(r"\d{1,2}", condition):
        day = int(condition)

        if not 1 <= day <= 31:
            fail(f"invalid day of month: {day}")

        cron = f"{minute} {hour} {day} * *"
        install_job(name, cron, command)
        return

    # --------------------------------------------------------
    # Mon
    #
    # Alias for Mon:1.
    # --------------------------------------------------------

    if re.fullmatch(r"[A-Za-z]{3}", condition):
        weekday = weekday_number(condition)

        cron = f"{minute} {hour} * * {weekday}"

        wrapped = (
            '[ "$(date +\\%d)" -le 7 ]'
            f" && {command}"
        )

        install_job(name, cron, wrapped)
        return

    # --------------------------------------------------------
    # Mon:1 .. Mon:4 / Mon:Last
    # --------------------------------------------------------

    m = re.fullmatch(
        r"([A-Za-z]{3}):(1|2|3|4|Last)",
        condition,
        re.IGNORECASE,
    )

    if m:
        weekday = weekday_number(m.group(1))
        ordinal = m.group(2).lower()

        cron = f"{minute} {hour} * * {weekday}"

        if ordinal == "last":
            #
            # Current day + 7 days belongs to another month.
            #
            wrapped = (
                '[ "$(date -d \'+7 days\' +\\%m)" '
                '!= "$(date +\\%m)" ]'
                f" && {command}"
            )

        else:
            n = int(ordinal)

            first_day = 1 + (n - 1) * 7
            last_day = first_day + 6

            wrapped = (
                f'd=$(date +\\%d); '
                f'[ "$d" -ge {first_day} ] && '
                f'[ "$d" -le {last_day} ]'
                f" && {command}"
            )

        install_job(name, cron, wrapped)
        return

    fail(f"invalid monthly condition: {condition}")


# ============================================================
# Main parser
# ============================================================

def main():
    args = sys.argv[1:]

    if not args:
        usage()
        return 0

    if args[0] in ("-h", "--help"):
        usage()
        return 0

    # --------------------------------------------------------
    # Optional name
    # --------------------------------------------------------

    name = None

    if args[0] in ("-n", "--name"):
        if len(args) < 2:
            fail("missing job name")

        name = args[1]
        validate_name(name)

        args = args[2:]

        if not args:
            usage()
            return 0

    if name is None:
        name = generated_name()

    # --------------------------------------------------------
    # month ...
    # --------------------------------------------------------

    if args[0].lower() == "month":
        handle_month(args, name)
        return 0

    # --------------------------------------------------------
    # day
    # weekend
    # workday
    # --------------------------------------------------------

    first = args[0].lower()

    if first in ("day", "weekend", "workday"):
        if len(args) < 4:
            fail(f"usage: every {first} at HH:mm CMD")

        if args[1].lower() != "at":
            fail("expected 'at'")

        hour, minute = parse_time(args[2])
        command = get_command(args, 3)

        if first == "day":
            days = "*"

        elif first == "weekend":
            days = "6,0"

        else:
            days = "1-5"

        cron = f"{minute} {hour} * * {days}"

        install_job(name, cron, command)
        return 0

    # --------------------------------------------------------
    # hour / minute
    # --------------------------------------------------------

    if first in ("hour", "minute"):
        unit = first

        index = 1
        start = None

        if (
            index < len(args)
            and args[index].lower() == "starting"
        ):
            if index + 1 >= len(args):
                fail("missing starting time")

            start = parse_time(args[index + 1])
            index += 2

        command = get_command(args, index)

        # every minute
        if unit == "minute":
            cron = "* * * * *"

            if start is None:
                install_job(name, cron, command)
                return 0

            hour, minute = start

            condition = strict_interval_condition(
                1,
                hour,
                minute,
            )

            install_job(
                name,
                "* * * * *",
                f"{condition} && {command}",
            )
            return 0

        # every hour
        if start is None:
            install_job(
                name,
                "0 * * * *",
                command,
            )
            return 0

        hour, minute = start

        #
        # Every hour starting HH:mm only needs a fixed
        # minute field. Once started, it repeats hourly.
        #
        condition = strict_interval_condition(
            60,
            hour,
            minute,
        )

        install_job(
            name,
            f"{minute} * * * *",
            f"{condition} && {command}",
        )

        return 0

    # --------------------------------------------------------
    # N minutes / N hours
    # --------------------------------------------------------

    if re.fullmatch(r"\d+", args[0]):
        if len(args) < 3:
            fail("missing interval unit or command")

        n = int(args[0])

        if n <= 0:
            fail("interval must be greater than zero")

        unit = args[1].lower()

        index = 2
        start = None

        if (
            index < len(args)
            and args[index].lower() == "starting"
        ):
            if index + 1 >= len(args):
                fail("missing starting time")

            start = parse_time(args[index + 1])
            index += 2

        command = get_command(args, index)

        # ----------------------------------------------------
        # N minutes
        # ----------------------------------------------------

        if unit in ("minute", "minutes"):
            if start is None:
                if n > 59:
                    fail(
                        "minute interval without 'starting' "
                        "must be between 1 and 59"
                    )

                cron = f"*/{n} * * * *"

                install_job(name, cron, command)
                return 0

            hour, minute = start

            condition = strict_interval_condition(
                n,
                hour,
                minute,
            )

            #
            # Exact interval semantics require checking each
            # minute because intervals such as 17 minutes do
            # not align naturally with cron hour boundaries.
            #
            install_job(
                name,
                "* * * * *",
                f"{condition} && {command}",
            )

            return 0

        # ----------------------------------------------------
        # N hours
        # ----------------------------------------------------

        if unit in ("hour", "hours"):
            if start is None:
                if n > 23:
                    fail(
                        "hour interval without 'starting' "
                        "must be between 1 and 23"
                    )

                cron = f"0 */{n} * * *"

                install_job(name, cron, command)
                return 0

            hour, minute = start

            interval_minutes = n * 60

            condition = strict_interval_condition(
                interval_minutes,
                hour,
                minute,
            )

            #
            # Only check once each hour at the requested
            # minute.
            #
            install_job(
                name,
                f"{minute} * * * *",
                f"{condition} && {command}",
            )

            return 0

        fail(f"invalid interval unit: {unit}")

    # --------------------------------------------------------
    # Mon
    # Mon,Wed
    # Mon-Thu
    # --------------------------------------------------------

    if (
        len(args) >= 4
        and args[1].lower() == "at"
    ):
        days = expand_weekdays(args[0])

        hour, minute = parse_time(args[2])
        command = get_command(args, 3)

        cron = f"{minute} {hour} * * {days}"

        install_job(name, cron, command)
        return 0

    fail("invalid expression; use: every -h")


if __name__ == "__main__":
    try:
        sys.exit(main())
    except KeyboardInterrupt:
        print("Interrupted.", file=sys.stderr)
        sys.exit(130)
