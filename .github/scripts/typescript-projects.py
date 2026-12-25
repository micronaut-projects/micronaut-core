#!/usr/bin/env python3
"""Says whether a repository has TypeScript test suites to run, for typescript-ci.yml.

    typescript-projects.py mentioned            does a file of the build name the TypeScript build plugin?
    typescript-projects.py registered <file>    does the list of tasks in the file have typescriptCheck?

Only Gradle knows whether a project applies the plugin: a version catalog may give it an alias, a convention plugin may
apply it, and `apply false` only puts it on the class path. The plugin registers the root typescriptCheck task where it
is applied. Asking Gradle takes a JDK and minutes, so a repository whose build does not name the plugin at all, as most
do not, is not asked. Naming it is no proof, so the answer to the first question only says whether to ask the second.

Writes present=true or present=false to $GITHUB_OUTPUT when it is set, and prints it. Run from the root of the repository.
"""
import os
import re
import sys

# The id as a string: in a plugins block, a version catalog (with a version after a colon in the short form) or an
# apply(...) of a convention plugin, which may name the class instead. Other plugins may have an id that begins with it.
PLUGIN = re.compile(r"""["'`]io\.micronaut\.build\.internal\.typescript["'`:]|\bMicronautTypeScriptPlugin\b""")
FILES = (".gradle", ".gradle.kts", ".toml", ".java", ".groovy", ".kt")
# What a build writes or checks out. Below src a directory of such a name is a package, as in io/micronaut/build.
SKIPPED = {".git", ".gradle", "build", "checkouts", "node_modules"}
TASK = re.compile(r"^typescriptCheck\b", re.MULTILINE)


def mentioned(root="."):
    for directory, names, files in os.walk(root):
        if "src" not in os.path.relpath(directory, root).split(os.sep):
            names[:] = [name for name in names if name not in SKIPPED]
        for name in files:
            if name.endswith(FILES):
                with open(os.path.join(directory, name), encoding="utf-8", errors="replace") as file:
                    if PLUGIN.search(file.read()):
                        return True
    return False


def registered(tasks):
    return TASK.search(tasks) is not None


def main(arguments):
    if arguments == ["mentioned"]:
        present = mentioned()
    elif len(arguments) == 2 and arguments[0] == "registered":
        with open(arguments[1], encoding="utf-8") as file:
            present = registered(file.read())
    else:
        print(__doc__, file=sys.stderr)
        return 2
    line = f"present={str(present).lower()}"
    print(line)
    if os.environ.get("GITHUB_OUTPUT"):
        with open(os.environ["GITHUB_OUTPUT"], "a", encoding="utf-8") as output:
            output.write(line + "\n")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
