package com.bydmate.app.ui.widget

import com.bydmate.app.ui.widget.WidgetQuickCommandExecutor.Result
import org.junit.Assert.*
import org.junit.Test

class WidgetCommandFeedbackTest {
    @Test fun `in flight command remains exclusive until its own completion`() {
        val gate = WidgetCommandGate()
        val beforeCommand = gate.revision
        val token = requireNotNull(gate.begin())
        assertTrue(gate.pending)
        assertNull(gate.begin()) // popup or standalone action while first command is delayed
        assertFalse(gate.canApplyRead(beforeCommand))
        assertTrue(gate.finish(token))
        assertFalse(gate.pending)
        val second = requireNotNull(gate.begin())
        assertFalse(gate.finish(token))
        assertTrue(gate.pending)
        gate.cancelScope()
        assertFalse(gate.finish(second))
        assertFalse(gate.pending)
    }

    @Test fun `only verified changed commands confirm`() {
        assertTrue(Result.Sent("confirmed", verified = true).confirmedChange())
        assertFalse(Result.Sent("sent", verified = false).confirmedChange())
        assertFalse(Result.Sent("limit", verified = true, changed = false).confirmedChange())
        assertFalse(Result.Rejected("reason").confirmedChange())
        assertFalse(Result.Failed.confirmedChange())
    }
    @Test fun `unverified result must never use success wording`() {
        assertEquals("Команда отправлена, состояние не подтверждено", Result.Sent("включено", verified = false).displayMessage())
        assertEquals("включено", Result.Sent("включено", verified = true).displayMessage())
    }
}
