package com.grimtorrenter.app;

import org.jboss.resteasy.reactive.RestForm;
import org.jboss.resteasy.reactive.multipart.FileUpload;

import java.util.List;

/** qBittorrent's multipart {@code torrents/add} (design_docs/0107): any number of
 * {@code torrents} file parts plus the text fields Sonarr, Radarr and Scryer send. Fields this
 * app ignores (savepath, autoTMM, skip_checking, ...) aren't bound at all. */
public class QbtAddForm {

    @RestForm("torrents")
    public List<FileUpload> torrents;

    @RestForm
    public String urls;

    @RestForm
    public String category;

    @RestForm
    public String tags;

    @RestForm
    public String stopped;

    @RestForm
    public String paused;

    @RestForm
    public String ratioLimit;

    @RestForm
    public String seedingTimeLimit;
}
