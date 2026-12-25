class Main:

    @staticmethod
    def main(args):
        args[0].run()

    @staticmethod
    def fail(args):
        raise ValueError("the main method failed")

    @staticmethod
    def run_and_fail(args):
        args[0].run()
        raise ValueError("the main method failed after the start")
