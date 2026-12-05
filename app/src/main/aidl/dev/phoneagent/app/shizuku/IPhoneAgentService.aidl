package dev.phoneagent.app.shizuku;

import dev.phoneagent.app.shizuku.ExecResult;

interface IPhoneAgentService {
    ExecResult execCommand(String command, long timeoutMs) = 1;
    int getUid() = 2;
    String getPrivilegeIdentity() = 3;
    byte[] captureScreenJpeg(int maxDim, int quality) = 4;
    void destroy() = 16777114;
}
