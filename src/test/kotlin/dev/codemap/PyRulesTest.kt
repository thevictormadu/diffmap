package dev.codemap

import com.intellij.testFramework.fixtures.BasePlatformTestCase
import dev.codemap.analysis.PyAnalyzer
import dev.codemap.analysis.asVersionOf
import dev.codemap.analysis.compare

/** The Python side of the declarations, entry points and look-hard rules. No package is installed. */
class PyRulesTest : BasePlatformTestCase() {
    private val py = PyAnalyzer()

    // Declarations

    fun `test functions and constants`() = assertEquals(
        listOf(
            "method a(x: int, y, *rest, key: str, **more)", "method b(n)", "method c()", "field D: Final[int]", "field e", "field f", "field g", "method h()", "method i()", "method top-level code",
        ).sorted(),
        members(
            "\"\"\"What it does.\"\"\"\nimport os\nasync def a(x: int, y=1, *rest, key: str, **more): pass\nb = lambda n: n\ndef c(): ...\nD: Final[int] = 1\ne, f = 1, 2\ng = load()\n" +
                "if os.name == 'nt':\n    def h(): pass\nelse:\n    def h(): pass\ntry:\n    import fast\nexcept ImportError:\n    def i(): pass\nstart()\nif __name__ == '__main__':\n    parser = make()\n    parser.run()\nos.environ['a'] = 'b'",
        ).sorted(),
    )

    fun `test classes`() {
        assertEquals(
            listOf("CLASS A", "CLASS Inner", "ENUM E", "INTERFACE P"),
            py.classesIn(parse("class A:\n    class Inner: pass\nclass E(enum.Enum):\n    X = 1\nclass P(Protocol[T]):\n    def a(self): ...")).map { "${it.kind} ${it.name}" }.sorted(),
        )
        assertEquals(
            listOf("field name: str", "field total", "constructor __init__(name)", "method size()", "method size.setter(value)", "method make(n)", "method help(a)", "method __len__()"),
            members("class A:\n    \"\"\"Text\"\"\"\n    name: str\n    def __init__(self, name):\n        self.name = name\n        self.total = 0\n    @property\n    def size(self): pass\n    @size.setter\n    def size(self, value): pass\n    @classmethod\n    def make(cls, n): pass\n    @staticmethod\n    def help(a): pass\n    def __len__(self): return 0")
                .sortedBy { row -> listOf("name:", "total", "__init__", "size()", "size.", "make", "help", "__len__").indexOfFirst { it in row } },
        )
    }

    fun `test several signatures are one row`() =
        assertEquals(listOf("method a(x)"), members("@overload\ndef a(x: int): ...\n@overload\ndef a(x: str): ...\ndef a(x): return x"))

    fun `test only the row that changed`() {
        changedRows("def a(): return 1\ndef b(): return 1", "def a():\n    # why\n    return 1\n\ndef b(): return 2", "b()")
        changedRows("A = 1\nB = 1", "A = 2\nB = 1", "A")
        changedRows("start()\ndef a(): pass", "start(1)\ndef a(): pass", "top-level code")
        changedRows("import a\ndef b(): pass", "import c\ndef b(): pass")
        changedRows("class A:\n    def a(self): pass\n    def b(self): pass", "class A:\n    def a(self): return 1\n    def b(self): pass", "a()")
    }

    fun `test a line that moves out of a block is a change`() =
        changedRows("def a(x):\n    if x:\n        b()\n        c()", "def a(x):\n    if x:\n        b()\n    c()", "a(x)")

    fun `test which files are read`() {
        for (path in listOf("a.py", "shop/a.py", "manage.py")) assertTrue(path, py.handles(path))
        for (path in listOf("a.pyi", "a.ipynb", "a_pb2.py", "a_pb2_grpc.py", ".venv/lib/a.py", "venv/lib/python3.12/site-packages/a.py", "a.txt")) assertFalse(path, py.handles(path))
        for (path in listOf("test_a.py", "a_test.py", "shop/tests.py", "tests/helpers.py", "conftest.py")) assertTrue(path, py.isTest(path))
        for (path in listOf("latest.py", "contest.py", "testing/a.py")) assertFalse(path, py.isTest(path))
    }

    // Entry points

    fun `test routes in FastAPI`() {
        val start = "from fastapi import APIRouter, FastAPI\napp = FastAPI()\nr = APIRouter(prefix='/books', tags=['a'])\n"
        assertEquals(listOf("GET /", "DELETE /books/{id}", "WebSocket /live"), labels("$start@app.get('/')\nasync def a(): pass\n@r.delete('/{id}')\ndef b(): pass\n@app.websocket('/live')\ndef c(): pass\ndef d(): pass"))
        assertEquals(listOf("PUT/PATCH /a"), labels("$start@app.api_route(path='/a', methods=['PUT', 'PATCH'])\ndef a(): pass"))
    }

    fun `test routes in Flask`() {
        val start = "import flask\nfrom flask import Blueprint\napp = flask.Flask(__name__)\nbp = Blueprint('a', __name__, url_prefix='/shop')\n"
        assertEquals(listOf("GET /", "GET/POST /shop/pay", "POST /shop/a"), labels("$start@app.route('/')\ndef a(): pass\n@bp.route('/pay', methods=['GET', 'POST'])\ndef b(): pass\n@bp.post('/a')\ndef c(): pass"))
    }

    fun `test other decorators are not routes`() =
        assertEquals(emptyList<String>(), labels("import redis\ncache = redis.Redis()\n@cache.get('/a')\ndef a(): pass\n@property\ndef b(): pass"))

    fun `test routes in Django`() {
        myFixture.addFileToProject("shop/__init__.py", "")
        val views = myFixture.addFileToProject("shop/views.py", "from django.views import View\ndef show(request, id): pass\ndef admin(request): pass\ndef help(request): pass\nclass Books(View):\n    def get(self, request): pass\n    def post(self, request): pass\n    def other(self, request): pass")
        myFixture.addFileToProject(
            "shop/urls.py",
            "from django.urls import path\nfrom django.contrib.auth.decorators import login_required\nfrom . import views\nfrom .views import Books\nurlpatterns = [path('books/<int:id>/', views.show), path('admin/', login_required(views.admin)), path('books/', Books.as_view())]",
        )
        val found = py.classesIn(views).flatMap { it.members }.mapNotNull(py::entryLabel)
        assertEquals(listOf("Any method /books/<int:id>", "Any method /admin", "GET /books", "POST /books"), found)
    }

    fun `test what runs when a file does`() {
        assertEquals(listOf("Loads a.py"), labels("start()\ndef a(): pass"))
        assertEquals(listOf("Runs a.py"), labels("def a(): pass\nif __name__ == \"__main__\":\n    a()"))
    }

    // Look-hard rules

    fun `test a failure that is hidden`() {
        code("def f():\n    try: a()\n    except E: pass", "Empty catch block")
        code("def f():\n    try: a()\n    except: ...", "Empty catch block")
        code("def f():\n    try: a()\n    except E: return None", "Error turned into null")
        code("def f():\n    try: a()\n    except E:\n        return", "Error turned into null")
        code("def f():\n    try: a()\n    except E: b = 1", "Exception swallowed")
        code("def f():\n    try: a()\n    except E as e: print('no')", "Exception swallowed")
        code("def f():\n    with suppress(E): a()", "Exception swallowed", imports = "from contextlib import suppress\n")
        for (block in listOf("except E: raise", "except E as e: raise B() from e", "except E as e: log(e)", "except E: log.exception('x')", "except E: log.error('x', exc_info=True)", "except ImportError: import b", "finally: b()"))
            code("def f():\n    try: a()\n    $block")
    }

    fun `test what leaves the program`() {
        code("def f(): requests.post('x')", "Calls over HTTP", imports = "import requests\n")
        code("def f(): r.get('x')", "Calls over HTTP", imports = "import requests as r\n")
        code("def f(): get('x')", "Calls over HTTP", imports = "from httpx import get\n")
        code("def f(): urlopen('x')", "Calls over HTTP", imports = "from urllib.request import urlopen\n")
        code("def f():\n    client = httpx.Client()\n    client.get('x')", "Calls over HTTP", imports = "import httpx\n")
        code("def f(): quote('x')", imports = "from urllib.parse import quote\n")
        code("def f(): open('x')", "Uses files")
        code("def f(): shutil.rmtree('x')", "Uses files", imports = "import shutil\n")
        code("def f(): os.remove('x')", "Uses files", imports = "import os\n")
        code("def f(): Path('x').read_text()", "Uses files", imports = "from pathlib import Path\n")
        code("def f():\n    p = Path('x') / 'y'\n    p.write_text('')", "Uses files", imports = "from pathlib import Path\n")
        code("def f(p: Path): p.unlink()", "Uses files", imports = "from pathlib import Path\n")
        code("def f(p): p.replace('a', 'b')")
        code("def f(): os.path.join('x')", imports = "import os\n")
        code("def f(): os.system('x')", "Starts a process", imports = "import os\n")
        code("def f(): run(['x'])", "Starts a process", imports = "from subprocess import run\n")
        code("def f(): run(['x'])", imports = "from .jobs import run\n")
        code("def f(): open('x')", imports = "from .shop import open\n")
    }

    fun `test writing to a database`() {
        code("def f(db): db.execute('INSERT INTO a VALUES (1)')", "Writes to database")
        code("def f(db): db.execute('''\n    update a set b = 1\n''')", "Writes to database")
        code("def f(db): db.execute('SELECT * FROM a')")
        code("def f():\n    \"\"\"Delete from the list what is old.\"\"\"")
        val django = "from django.db import models\nclass Book(models.Model): pass\n"
        code("def f(): Book.objects.create(a=1)", "Writes to database", imports = django)
        code("def f(): Book.objects.filter(a=1).delete()", "Writes to database", imports = django)
        code("def f(book: Book): book.save()", "Writes to database", imports = django)
        code("def f(): Book.objects.filter(a=1).first()", imports = django)
        code("def f(book): book.save()")
        code("def f(session: Session): session.add(1)", "Writes to database", imports = "from sqlalchemy.orm import Session\n")
        code("def f(): db.session.commit()", "Writes to database", imports = "from flask_sqlalchemy import SQLAlchemy\ndb = SQLAlchemy()\n")
        code("def f(names: set): names.add(1)")
    }

    fun `test what a change took away`() {
        changed("def f(a):\n    if not a: raise E()\n    b(a)", "def f(a):\n    b(a)", "f(a): Validation removed")
        changed("def f(a):\n    assert a\n    b(a)", "def f(a):\n    b(a)", "f(a): Validation removed")
        changed("def f(a):\n    if a and c: b(a)", "def f(a):\n    if a: b(a)", "f(a): Condition removed")
        changed("def f(a): b(a)", "def f(a):\n    if a: b(a)")
        changed("def f(a): pass", "def f(a, b): pass", "f(a, b): Public signature changed")
        changed("def _f(a): pass", "def _f(a, b): pass")
    }

    fun `test access and routes`() {
        changed("@login_required\ndef f(r): pass", "def f(r): pass", "f(r): Access rule changed")
        changed("@permission_required('a')\ndef f(r): pass", "@permission_required('b')\ndef f(r): pass", "f(r): Access rule changed")
        changed("def f(u=Depends(user)): pass", "def f(): pass", "f(): Access rule changed", "f(): Public signature changed", imports = "from fastapi import Depends\n")
        changed("@login_required\nclass A: pass", "class A: pass", "A: Access rule changed")
        changed("@transaction.atomic\ndef f(): pass", "def f(): pass", "f(): Transaction rule changed")
    }

    private fun parse(text: String, path: String = "a.py") = py.parse(project, text, path).asVersionOf("${project.basePath}/$path")
    private fun members(text: String) = py.classesIn(parse(text)).single().members.map { "${it.kind.name.lowercase()} ${it.signature}" }

    private fun labels(text: String): List<String> = py.classesIn(myFixture.configureByText("a.py", text)).flatMap { it.members }.mapNotNull(py::entryLabel)

    private fun code(function: String, vararg expected: String, imports: String = "") {
        val row = py.classesIn(myFixture.configureByText("a.py", imports + function)).flatMap { it.members }.single { it.name == "f" }
        assertEquals(function, expected.toList(), py.reasonsInCode(row))
    }

    private fun changedRows(old: String, new: String, vararg expected: String) =
        assertEquals(expected.toList(), compare(py.classesIn(parse(old)), py.classesIn(parse(new)), py).members.map { it.member.signature })

    private fun changed(old: String, new: String, vararg expected: String, imports: String = "") {
        val result = compare(py.classesIn(parse(imports + old)), py.classesIn(parse(imports + new)), py)
        val actual = result.classes.flatMap { c -> c.reasons.map { "${c.name}: $it" } } + result.members.flatMap { m -> m.reasons.map { "${m.member.signature}: $it" } }
        assertEquals(new, expected.toList(), actual)
    }
}
