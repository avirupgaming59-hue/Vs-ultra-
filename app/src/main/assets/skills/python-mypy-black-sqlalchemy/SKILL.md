---
id: python-mypy-black-sqlalchemy
title: Python Quality, Mypy, Black, FastAPI & SQLAlchemy/SQLModel
description: Strict typed Python APIs, SQLModel/SQLAlchemy parameterization, Black formatting & pytest/mypy verification.
triggers: python, mypy, black, sqlmodel, sqlalchemy, fastapi, django, drf, ruff, pytest, pydantic
source: https://github.com/fastapi/full-stack-fastapi-template
---

# Python Polyglot & Audit Rules
- **Type Safety (`python/mypy`)**: Annotate parameters/returns cleanly, narrow `Optional[T]` before attribute access, and flag bare `except:` or mutable default `=[]`/`={}`.
- **Style (`psf/black`)**: Keep 88-char clean formatting, organized imports, and context-managed I/O (`with open(...)`).
- **ORM & SQL (`sqlalchemy` / `sqlmodel`)**: Separate DB table classes from public response schemas (never leak `password_hash`), always bind parameters in `text()`, and eagerly load relations to prevent N+1 queries.
- **Safety**: Ban `eval()`, `exec()`, `pickle.loads()`, and `subprocess(..., shell=True)` on user input.
