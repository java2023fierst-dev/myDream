package ru.mydream.em63.protocol;

/** Команда представительского уровня внутри JOB-файла. */
public interface JobCommand {

    /** Текстовое представление команды для записи в JOB-файл. */
    String render();
}
