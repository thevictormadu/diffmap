import functools


def logged(run):
    @functools.wraps(run)
    def around(*args, **kwargs):
        print(run.__name__)
        return run(*args, **kwargs)

    return around
