"""What PythonMainMethodTest starts as a process of its own."""
import sys

from jakarta.inject import Singleton
from micronaut.context import ApplicationContext
from micronaut.runtime import Micronaut

SEEN: list[str] = []


@Singleton
class SeenModule:

    def seen(self) -> str:
        return ",".join(SEEN)


class Launched:

    @staticmethod
    def main(args: list[str]) -> None:
        command = args.pop(0)
        print(f"main got {len(args)} arguments: {' '.join(args)}")
        if command == "exit":
            sys.exit(int(args[0]))
        if command == "exit-none":
            sys.exit()
        if command == "exit-float":
            sys.exit(0.0)
        if command == "exit-message":
            sys.exit("no such file")
        if command == "fail":
            raise ValueError("the main method failed")
        if command == "application":
            SEEN.append("main")
            context = ApplicationContext.run()
            try:
                print(f"the application sees [{context.getBean(SeenModule).seen()}]")
            finally:
                context.close()
            print(f"main sees [{','.join(SEEN)}]")
        if command == "serve":
            Micronaut.run(Launched)
            if args:
                sys.exit(int(args[0]))
            raise ValueError("the main method failed after the start")
        if command == "leave-open":
            ApplicationContext.run()
            print("main leaves the application open")
            if args:
                sys.exit(int(args[0]))


class LaunchedWithoutHint:

    @staticmethod
    def main(args: list[str]):
        print(f"no hint got {args[0]}")
        return None
