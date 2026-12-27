from flask import Flask, request

from . import till

app = Flask(__name__)


@app.route("/charge", methods=["POST"])
def charge():
    till.charge(request.account, 3)
    return "ok"
