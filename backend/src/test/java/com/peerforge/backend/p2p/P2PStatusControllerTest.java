package com.peerforge.backend.p2p;

import com.peerforge.backend.common.GlobalExceptionHandler;
import com.peerforge.backend.security.JwtService;
import com.peerforge.backend.security.UserStore;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(P2PStatusController.class)
@Import(GlobalExceptionHandler.class)
@WithMockUser(username = "alice")
class P2PStatusControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private P2PClient p2pClient;

    @MockitoBean
    private JwtService jwtService;

    @MockitoBean
    private UserStore userStore;

    @Test
    void returnsNodeStatus() throws Exception {
        when(p2pClient.getNodeInfo()).thenReturn(new P2PClient.NodeInfo(
                "12D3KooWG6eQWbVMG28MyvuZtCHDRGVPwrQytNQAJDTt1SigYKNd",
                List.of("/ip4/127.0.0.1/tcp/4001/p2p/12D3KooWG6eQWbVMG28MyvuZtCHDRGVPwrQytNQAJDTt1SigYKNd"),
                List.of("12D3KooWPr6UouCfWGw1Ag2mybAxZioW8a1sK2NENB9i4Qf1aCBq"),
                new byte[32]
        ));

        mockMvc.perform(get("/api/v1/p2p/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.peerId").value("12D3KooWG6eQWbVMG28MyvuZtCHDRGVPwrQytNQAJDTt1SigYKNd"))
                .andExpect(jsonPath("$.connectedPeers[0]").value("12D3KooWPr6UouCfWGw1Ag2mybAxZioW8a1sK2NENB9i4Qf1aCBq"));
    }
}
