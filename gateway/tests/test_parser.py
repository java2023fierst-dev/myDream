"""Тесты разбора файлов данных прикладного уровня."""

from __future__ import annotations

from datetime import datetime

from em63_gateway.normalize import (
    build_alarm_event,
    build_shot_record,
    decode_machine_status,
    detect_shot_gap,
)
from em63_gateway.parser import (
    coerce,
    parse_event_dat,
    parse_getid_dat,
    parse_machine_ini,
    parse_report_dat,
    parse_status_dat,
    parse_timestamp,
    split_fields,
)


def test_parse_report_dat_matches_specification_example():
    text = (
        "DATE,TIME,COUNT,ActCntCyc,ActCntCycRej,ActFrcClp,@ActMyPara\n"
        "19971208,10:15:50,1,1000,5,800.4,30.6\n"
        "19971208,10:16:10,2,1001,5,800.3,30.2\n"
    )
    header, records = parse_report_dat(text)

    assert header[0] == "DATE" and header[-1] == "@ActMyPara"
    assert len(records) == 2
    assert records[0]["ActCntCyc"] == 1000
    assert records[0]["ActFrcClp"] == 800.4
    assert records[1]["@ActMyPara"] == 30.2


def test_parse_report_dat_skips_truncated_trailing_row():
    text = (
        "DATE,TIME,COUNT,ActCntCyc\n"
        "19971208,10:15:50,1,1000\n"
        "19971208,10:16:1\n"
    )
    _, records = parse_report_dat(text)
    assert len(records) == 1


def test_parse_status_dat_token_value_form():
    assert parse_status_dat("ActStsMach 0A001\n") == {"ActStsMach": "0A001"}


def test_parse_status_dat_csv_form_takes_last_row():
    text = "ActStsMach,ActTmpOil\n0A000,44.1\n0S001,45.7\n"
    assert parse_status_dat(text) == {"ActStsMach": "0S001", "ActTmpOil": 45.7}


def test_parse_event_dat_matches_specification_example():
    text = (
        '1,199701208,10:16:30,1002,1,0003,"Value out of range"\n'
        '2,199701208,10:16:39,1002,0,0003,"Value out of range"\n'
    )
    events = parse_event_dat(text)

    assert len(events) == 2
    assert events[0]["active"] is True
    assert events[1]["active"] is False
    assert events[0]["code"] == "0003"
    assert events[0]["text"] == "Value out of range"
    assert events[0]["cycle_count"] == 1002


def test_parse_getid_dat_reads_parameter_passport():
    text = (
        'ActTimFill[1],N,3,1,0,"Seconds","Actual Fill Time for injection unit 1"\n'
        'SetTimCyc,N,3,1,1,"Seconds","Overall Cycle Time Setpoint"\n'
        '@SetMyBoolPara_1,B,1,0,1,"","First boolean parameter"\n'
    )
    parameters = parse_getid_dat(text)

    assert set(parameters) == {"ActTimFill[1]", "SetTimCyc", "@SetMyBoolPara_1"}
    assert parameters["ActTimFill[1]"].is_numeric
    assert parameters["ActTimFill[1]"].writable is False
    assert parameters["SetTimCyc"].writable is True
    assert parameters["SetTimCyc"].unit == "Seconds"
    assert parameters["@SetMyBoolPara_1"].data_type == "B"


def test_split_fields_keeps_array_indices_intact():
    assert split_fields("DATE,TIME,ActTmpBrlZn[1,1],SetDescMat[2,1]") == [
        "DATE",
        "TIME",
        "ActTmpBrlZn[1,1]",
        "SetDescMat[2,1]",
    ]
    assert split_fields('1,"текст, с запятой",2') == ['1', '"текст, с запятой"', "2"]


def test_parse_getid_dat_handles_array_parameter_names():
    text = (
        'ActTmpBrlZn[1,1],N,3,1,0,"Celsius","Barrel Zone 1 Actual Temperature"\n'
        'SetDescMat[2,1],A,256,0,1,"","Material Name"\n'
    )
    parameters = parse_getid_dat(text)

    assert set(parameters) == {"ActTmpBrlZn[1,1]", "SetDescMat[2,1]"}
    assert parameters["ActTmpBrlZn[1,1]"].unit == "Celsius"
    assert parameters["SetDescMat[2,1]"].writable is True


def test_parse_report_dat_handles_array_columns():
    text = (
        "DATE,TIME,COUNT,ActTmpBrlZn[1,1],ActTmpBrlZn[1,2]\n"
        "19971208,10:15:50,1,215.4,228.1\n"
    )
    header, records = parse_report_dat(text)

    assert header == ["DATE", "TIME", "COUNT", "ActTmpBrlZn[1,1]", "ActTmpBrlZn[1,2]"]
    assert records[0]["ActTmpBrlZn[1,2]"] == 228.1


def test_parse_getid_dat_accepts_semicolon_separated_entries():
    text = 'ActTimCyc,N,3,1,0,"Seconds","Actual Cycle Time";ActFrcClp,N,5,1,0,"KN","Clamp Force";'
    parameters = parse_getid_dat(text)
    assert set(parameters) == {"ActTimCyc", "ActFrcClp"}


def test_parse_machine_ini():
    text = (
        "[MACHINES]\n"
        "1=mach_10\n"
        "\n"
        "[mach_10]\n"
        "SESSIONPATH=\\\\sv1\\vol1\\mach_10\n"
        "MAXSESSIONS=4\n"
    )
    machines = parse_machine_ini(text)
    assert machines["mach_10"]["SESSIONPATH"] == "\\\\sv1\\vol1\\mach_10"
    assert machines["mach_10"]["MAXSESSIONS"] == "4"


def test_parse_timestamp_tolerates_nine_digit_date_from_specification():
    # В примерах стандарта встречается дата с лишним нулём: «199701208» вместо
    # «19971208» — соседние строки того же примера датированы 8 декабря 1997 г.
    assert parse_timestamp("199701208", "10:16:30") == datetime(1997, 12, 8, 10, 16, 30)
    assert parse_timestamp("19971208", "10:16:30") == datetime(1997, 12, 8, 10, 16, 30)
    assert parse_timestamp("bad", "10:16:30") is None


def test_coerce_distinguishes_numbers_and_text():
    assert coerce("1000") == 1000
    assert coerce("800.4") == 800.4
    assert coerce('"MOLD-1314"') == "MOLD-1314"
    assert coerce("  ") is None


def test_decode_machine_status_all_positions():
    status = decode_machine_status("0A001")
    assert status.powered is True
    assert status.mode == "AUTOMATIC"
    assert status.assistance_required is False
    assert status.last_cycle_bad is False
    assert status.alarm_active is True
    assert status.producing is True

    stopped = decode_machine_status("1M210")
    assert stopped.powered is False
    assert stopped.mode == "MANUAL"
    assert stopped.assistance_required is True
    assert stopped.last_cycle_bad is True
    assert stopped.producing is False


def test_build_shot_record_extracts_service_fields():
    record = build_shot_record(
        "imm-07",
        {"DATE": 19971208, "TIME": "10:15:50", "COUNT": 1, "ActCntCyc": 1000, "ActTimCyc": 12.1},
        gateway_time=datetime(2026, 1, 1, 0, 0, 0),
    )
    assert record.sequence == 1
    assert record.cycle_count == 1000
    assert record.machine_time == datetime(1997, 12, 8, 10, 15, 50)
    assert set(record.values) == {"ActCntCyc", "ActTimCyc"}


def test_build_alarm_event_from_parsed_row():
    row = parse_event_dat('7,19971208,11:50:31,1103,1,0010,"Clamping force too high"\n')[0]
    event = build_alarm_event("imm-07", row, gateway_time=datetime(2026, 1, 1))
    assert event.index == 7
    assert event.active is True
    assert event.code == "0010"
    assert event.text == "Clamping force too high"
    assert event.cycle_count == 1103


def test_detect_shot_gap_ignores_counter_reset():
    assert detect_shot_gap(100, 101) == 0
    assert detect_shot_gap(100, 105) == 4
    assert detect_shot_gap(100, 3) == 0
    assert detect_shot_gap(None, 5) == 0
