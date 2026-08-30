"""Тесты сессионного и представительского уровней EUROMAP 63."""

from __future__ import annotations

from datetime import datetime

import pytest

from em63_gateway.models import JobCommandResult, SessionResponse
from em63_gateway.protocol import (
    EventSpec,
    GetIdSpec,
    JobFile,
    ReportSpec,
    SetSpec,
    build_job_response,
    build_session_request,
    build_session_response,
    connect_command,
    execute_command,
    format_machine_time,
    parse_job_file,
    parse_job_response,
    parse_session_request,
    parse_session_response,
    session_filename,
)


def test_session_filename_follows_standard():
    assert session_filename(0) == "SESS0000.REQ"
    assert session_filename(3, "rsp") == "SESS0003.RSP"
    with pytest.raises(ValueError):
        session_filename(10_000)


def test_build_session_request_matches_specification_example():
    text = build_session_request(
        [connect_command(0), execute_command("\\\\sv1\\vol1\\mach03\\any.job", 1)]
    )
    assert text.splitlines() == [
        "00000000 CONNECT;",
        '00000001 EXECUTE "\\\\sv1\\vol1\\mach03\\any.job";',
    ]


def test_parse_session_request_round_trip():
    commands = parse_session_request(
        '00000001 EXECUTE "commands\\report.job"; // комментарий\n00000002 CONNECT;'
    )
    assert [(c.identifier, c.command, c.argument) for c in commands] == [
        ("00000001", "EXECUTE", "commands\\report.job"),
        ("00000002", "CONNECT", None),
    ]


def test_parse_session_response_handles_mixed_results():
    text = (
        "00000000 PROCESSED ;\n"
        '00000001 ERROR 05 00000014 "Job file not found." ;\n'
    )
    responses = parse_session_response(text)
    assert [r.identifier for r in responses] == ["00000000", "00000001"]
    assert responses[0].processed
    assert responses[1].failed
    assert responses[1].error_code == "00000014"
    assert responses[1].description == "Job file not found."


def test_session_response_round_trip():
    original = [
        SessionResponse("00000000", True, info="IMM-07"),
        SessionResponse(
            "00000001", False, error_class="05", error_code="00000011", description="bad"
        ),
    ]
    parsed = parse_session_response(build_session_response(original))
    assert parsed[0].processed and parsed[0].info == "IMM-07"
    assert parsed[1].failed and parsed[1].description == "bad"


def test_report_spec_renders_standard_syntax():
    spec = ReportSpec(
        name="spc",
        target="\\\\server1\\vol1\\mach_10\\prot\\spc.dat",
        parameters=["DATE", "TIME", "COUNT", "ActCntCyc"],
        cyclic="SHOT 1",
        session=1000,
    )
    rendered = spec.render()
    assert rendered.startswith('REPORT spc APPEND "\\\\server1')
    assert "START IMMEDIATE" in rendered
    assert "STOP NEVER" in rendered
    assert "CYCLIC SHOT 1" in rendered
    assert "SESSION 1000" in rendered
    assert rendered.rstrip().endswith("ActCntCyc;")


def test_parse_job_file_recovers_all_commands():
    job = JobFile(
        name="collect",
        response_path="/work/collect.rsp",
        commands=[
            ReportSpec(
                name="spc",
                target="/work/shots.dat",
                parameters=["DATE", "TIME", "COUNT", "ActCntCyc", "ActTimCyc"],
            ),
            EventSpec(name="alarms", target="/work/alarms.dat", mode="APPEND"),
            GetIdSpec(target="/work/getid.dat"),
            SetSpec(token="SetTimMach", value="10150019971201"),
        ],
    )

    parsed = parse_job_file(job.render())

    assert parsed.name == "collect"
    assert parsed.response_path == "/work/collect.rsp"
    report, event, getid, setter = parsed.commands
    assert isinstance(report, ReportSpec)
    assert report.parameters == ["DATE", "TIME", "COUNT", "ActCntCyc", "ActTimCyc"]
    assert report.cyclic == "SHOT 1"
    assert isinstance(event, EventSpec)
    assert event.event_type == "ALARMS" and event.mode == "APPEND"
    assert isinstance(getid, GetIdSpec) and getid.target == "/work/getid.dat"
    assert isinstance(setter, SetSpec) and setter.token == "SetTimMach"


def test_parse_job_file_accepts_specification_example():
    text = """
JOB pd RESPONSE "\\\\server1\\vol1\\mach_10\\pd.log";

REPORT spc
  APPEND "\\\\server1\\vol1\\mach_10\\prot\\spc.dat"
  START IMMEDIATE          // start the report immediate
  STOP NEVER               // no special stop condition
  CYCLIC SHOT 1            // record parameters every shot
  SESSION 1000             // record 1000 cycles
  PARAMETERS
    DATE,
    TIME,
    COUNT,
    ActCntCyc,
    ActCntCycRej,
    ActFrcClp;
"""
    job = parse_job_file(text)
    assert job.name == "pd"
    report = job.commands[0]
    assert isinstance(report, ReportSpec)
    assert report.session == 1000
    assert report.parameters[-1] == "ActFrcClp"
    assert report.stop == "NEVER"


def test_parse_job_response_handles_processed_and_error():
    text = (
        'COMMAND 1 PROCESSED "JOB command" 19971207 10:15:32\n'
        'COMMAND 2 ERROR 06 00000016 "DOWNLOAD operation denied." 19971207 11:35:13\n'
    )
    results = parse_job_response(text)
    assert results[0].processed and results[0].info == "JOB command"
    assert results[0].timestamp == datetime(1997, 12, 7, 10, 15, 32)
    assert results[1].failed and results[1].error_code == "00000016"


def test_job_response_round_trip():
    original = [
        JobCommandResult(index=1, processed=True, info="JOB command"),
        JobCommandResult(
            index=2, processed=False, info="denied", error_class="06", error_code="00000016"
        ),
    ]
    parsed = parse_job_response(build_job_response(original))
    assert [r.index for r in parsed] == [1, 2]
    assert parsed[0].processed
    assert parsed[1].failed


def test_format_machine_time_uses_hhmmssyyyymmdd():
    assert format_machine_time(datetime(1997, 12, 1, 10, 15, 0)) == "10150019971201"
